/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#include "xenia/cpu/compiler/passes/preempt_check_injection_pass.h"

#include <cstdint>
#include <vector>

#include "xenia/base/cvar.h"
#include "xenia/cpu/hir/hir_builder.h"

DECLARE_bool(guest_scheduler);
DECLARE_bool(log_safepoint_pc);

namespace xe {
namespace cpu {
namespace compiler {
namespace passes {

using namespace xe::cpu::hir;

namespace {

bool IsCallLikeOpcode(const OpcodeInfo* opcode) {
  return opcode == &OPCODE_CALL_info || opcode == &OPCODE_CALL_TRUE_info ||
         opcode == &OPCODE_CALL_INDIRECT_info ||
         opcode == &OPCODE_CALL_INDIRECT_TRUE_info ||
         opcode == &OPCODE_CALL_EXTERN_info;
}

}  // namespace

PreemptCheckInjectionPass::PreemptCheckInjectionPass() : CompilerPass() {}

PreemptCheckInjectionPass::~PreemptCheckInjectionPass() {}

bool PreemptCheckInjectionPass::Run(HIRBuilder* builder) {
  // The bool return is pass success, not whether anything changed, and Compile
  // aborts the whole function on false.
  //
  // Read the cvar here, not in the ctor, so a per-title override applies.
  // Also inject when log_safepoint_pc is explicitly enabled for diagnostics
  // so host-threaded (guest_scheduler=false) stall dumps get exact loop PCs.
  if ((!cvars::guest_scheduler && !cvars::log_safepoint_pc) ||
      !builder->first_block()) {
    return true;
  }
  // Snapshot existing blocks before injecting any CheckPreempt() instructions
  // (HIRBuilder::CheckPreempt may append an empty trailing block with
  // ordinal=0xFFFF if current_block_ was terminated).
  std::vector<Block*> orig_blocks;
  for (auto block = builder->first_block(); block != nullptr;
       block = block->next) {
    orig_blocks.push_back(block);
  }
  const size_t block_count = orig_blocks.size();
  // Block::ordinal is uint16_t (0xFFFF is sentinel). Guard against overflow.
  const bool use_ordinal_index = block_count < 0xFFFFu;
  if (use_ordinal_index) {
    for (size_t i = 0; i < block_count; ++i) {
      orig_blocks[i]->ordinal = static_cast<uint16_t>(i);
    }
  }
  std::vector<uint8_t> seen(block_count, 0);
  std::vector<uint8_t> needs_check(block_count, 0);
  bool has_call = false;
  bool has_back_edge = false;

  auto find_block_index = [&](const Block* target) -> size_t {
    if (!target) {
      return block_count;
    }
    if (use_ordinal_index) {
      const size_t idx = target->ordinal;
      if (idx < block_count && orig_blocks[idx] == target) {
        return idx;
      }
      return block_count;
    }
    for (size_t i = 0; i < block_count; ++i) {
      if (orig_blocks[i] == target) {
        return i;
      }
    }
    return block_count;
  };

  // Blocks are laid out in guest address order, so every intra-function cycle
  // branches to an already-seen block. Calls, recursion and indirect branches
  // (bcctr lowers to CallIndirect) re-enter at the entry block. Strictly
  // acyclic leaf functions (no back-edges and no call-like ops) execute in
  // bounded O(1) instructions and cannot hang a CPU without a caller loop or
  // recursive caller already carrying a safepoint.
  for (size_t i = 0; i < block_count; ++i) {
    Block* block = orig_blocks[i];
    seen[i] = 1;
    // Scan every instruction: a back-edge is not always in the trailing
    // branch run. A loop ending its block with a call hides the loop branch
    // from a tail-backward walk, leaving it to spin with no safepoint.
    for (auto instr = block->instr_head; instr != nullptr;
         instr = instr->next) {
      if (IsCallLikeOpcode(instr->opcode)) {
        has_call = true;
      }
      Label* label = nullptr;
      if (instr->opcode == &OPCODE_BRANCH_info) {
        label = instr->src1.label;
      } else if (instr->opcode == &OPCODE_BRANCH_TRUE_info ||
                 instr->opcode == &OPCODE_BRANCH_FALSE_info) {
        label = instr->src2.label;
      }
      if (label && label->block) {
        const size_t target_idx = find_block_index(label->block);
        if (target_idx < block_count && seen[target_idx]) {
          needs_check[target_idx] = 1;
          has_back_edge = true;
        }
      }
    }
  }
  if (!has_call && !has_back_edge) {
    return true;
  }
  if (has_call) {
    needs_check[0] = 1;
  }
  for (size_t i = 0; i < block_count; ++i) {
    if (!needs_check[i]) {
      continue;
    }
    Block* block = orig_blocks[i];
    // A block holding only fake instructions falls through, so the check
    // lands in the first real successor, still on every cycle through it.
    for (auto b = block; b != nullptr; b = b->next) {
      auto first = b->instr_head;
      for (; first && first->IsFake(); first = first->next) {
      }
      if (first) {
        if (first->GetOpcodeNum() != OPCODE_CHECK_PREEMPT) {
          // Carry the guest address of the safepoint so the backend can record
          // where a fiber last checked in. A fiber that stops yielding is
          // otherwise only locatable by its link register, which points at the
          // last call it made rather than the loop it is stuck in.
          uint32_t guest_address = 0;
          for (auto s = b->instr_head; s; s = s->next) {
            if (s->opcode == &OPCODE_SOURCE_OFFSET_info) {
              guest_address = uint32_t(s->src1.offset);
              break;
            }
          }
          Instr* check = builder->CheckPreempt();
          check->src1.offset = guest_address;
          check->MoveBefore(first);
        }
        break;
      }
    }
  }
  return true;
}

}  // namespace passes
}  // namespace compiler
}  // namespace cpu
}  // namespace xe
