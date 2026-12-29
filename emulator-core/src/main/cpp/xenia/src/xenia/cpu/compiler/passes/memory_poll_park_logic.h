/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_CPU_COMPILER_PASSES_MEMORY_POLL_PARK_LOGIC_H_
#define XENIA_CPU_COMPILER_PASSES_MEMORY_POLL_PARK_LOGIC_H_

#include <cstdint>
#include <unordered_set>
#include <vector>

namespace xe {
namespace cpu {
namespace compiler {
namespace passes {
namespace memory_poll_logic {

struct ContextByteRange {
  uint64_t start = 0;
  uint64_t end = 0;
};

inline bool OverlapsStoredContextRange(
    const std::vector<ContextByteRange>& stored_ranges, uint64_t start,
    uint64_t size) {
  if (size == 0) {
    return false;
  }
  const uint64_t end = start + size;
  for (const ContextByteRange& r : stored_ranges) {
    if (start < r.end && r.start < end) {
      return true;
    }
  }
  return false;
}

// Abstract representation of a candidate self-loop body for testing whether
// any polled memory LOAD/LOAD_OFFSET address depends on loop-carried context
// state (STORE_CONTEXT -> LOAD_CONTEXT across iterations), such as strlen /
// memchr pointer increments or linked-list walks.
enum class LoopOpKind : uint8_t {
  kLoadContext,
  kStoreContext,
  kLoad,
  kLoadOffset,
  kDataOp,
};

struct LoopOp {
  LoopOpKind kind = LoopOpKind::kDataOp;
  uint32_t dest = 0;         // 0 = no destination value
  uint32_t src[3] = {};      // 0 = unused value operand
  uint64_t ctx_offset = 0;   // valid for kLoadContext / kStoreContext
  uint64_t ctx_size = 0;     // byte width for kLoadContext / kStoreContext
};

// Returns true iff every kLoad / kLoadOffset address operand in |ops| is
// independent of guest context byte ranges written by kStoreContext inside the
// same self-loop.
inline bool ArePolledLoadAddressesLoopInvariant(
    const std::vector<LoopOp>& ops) {
  std::vector<ContextByteRange> stored_ranges;
  stored_ranges.reserve(ops.size());
  for (const LoopOp& op : ops) {
    if (op.kind == LoopOpKind::kStoreContext && op.ctx_size > 0) {
      stored_ranges.push_back({op.ctx_offset, op.ctx_offset + op.ctx_size});
    }
  }
  if (stored_ranges.empty()) {
    return true;
  }
  std::unordered_set<uint32_t> loop_carried_mutated;
  for (const LoopOp& op : ops) {
    switch (op.kind) {
      case LoopOpKind::kStoreContext:
        break;
      case LoopOpKind::kLoadContext:
        if (op.dest != 0 &&
            OverlapsStoredContextRange(stored_ranges, op.ctx_offset,
                                       op.ctx_size)) {
          loop_carried_mutated.insert(op.dest);
        }
        break;
      case LoopOpKind::kLoad:
        if (op.src[0] != 0 && loop_carried_mutated.count(op.src[0])) {
          return false;
        }
        break;
      case LoopOpKind::kLoadOffset:
        if ((op.src[0] != 0 && loop_carried_mutated.count(op.src[0])) ||
            (op.src[1] != 0 && loop_carried_mutated.count(op.src[1]))) {
          return false;
        }
        break;
      case LoopOpKind::kDataOp:
        if (op.dest != 0) {
          for (uint32_t s : op.src) {
            if (s != 0 && loop_carried_mutated.count(s)) {
              loop_carried_mutated.insert(op.dest);
              break;
            }
          }
        }
        break;
    }
  }
  return true;
}

}  // namespace memory_poll_logic
}  // namespace passes
}  // namespace compiler
}  // namespace cpu
}  // namespace xe

#endif  // XENIA_CPU_COMPILER_PASSES_MEMORY_POLL_PARK_LOGIC_H_
