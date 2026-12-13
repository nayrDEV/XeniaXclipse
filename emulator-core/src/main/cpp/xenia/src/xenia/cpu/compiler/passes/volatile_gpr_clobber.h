/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_CPU_COMPILER_PASSES_VOLATILE_GPR_CLOBBER_H_
#define XENIA_CPU_COMPILER_PASSES_VOLATILE_GPR_CLOBBER_H_

#include <cstdint>

namespace xe {
namespace cpu {
namespace compiler {
namespace passes {
namespace volatile_clobber {

// Mirrors hir::LoadStoreFlags::LOAD_STORE_POSSIBLE_MMIO (static_asserted in
// register_allocation_pass.cc and a64_seq_memory.cc).
inline constexpr uint16_t kLoadStoreFlagPossibleMmio = 1u << 2;

// Only 32-bit guest LOAD/LOAD_OFFSET/STORE/STORE_OFFSET can lower to
// CallNativeSafe(MMIOAwareLoad/Store) on A64.
inline constexpr bool Is32BitLoadStoreMmioCandidate(
    bool is_load_or_load_offset, bool is_store, bool is_store_offset,
    bool dest_is_i32, bool src2_is_i32, bool src3_is_i32) {
  if (is_load_or_load_offset) {
    return dest_is_i32;
  }
  if (is_store) {
    return src2_is_i32;
  }
  if (is_store_offset) {
    return src3_is_i32;
  }
  return false;
}

// Determines whether a 32-bit guest load/store may clobber caller-saved
// volatile GPRs (x5-x13 on A64).
// - Legacy mode (!precise_load_clobber): conservatively assumes every 32-bit
//   load/store may call MMIOAwareLoad/Store.
// - Precise mode: returns true iff inline MMIO checks are enabled globally OR
//   this instruction was snapshotted with LOAD_STORE_POSSIBLE_MMIO before
//   optimization/register allocation.
inline constexpr bool LoadStore32ClobbersVolatileGprs(
    bool is_32bit_candidate, uint16_t instr_flags, bool precise_load_clobber,
    bool emit_inline_mmio_checks) {
  if (!is_32bit_candidate) {
    return false;
  }
  if (!precise_load_clobber) {
    return true;
  }
  if (emit_inline_mmio_checks) {
    return true;
  }
  return (instr_flags & kLoadStoreFlagPossibleMmio) != 0u;
}

// Emitter-side counterpart for 32-bit LOAD/LOAD_OFFSET/STORE/STORE_OFFSET.
// In precise mode the emitter strictly obeys the pre-RA snapshot bit so a
// concurrent thread recording accessed_mmio mid-compile can never cause the
// emitter to emit CallNativeSafe across a live volatile GPR. If an instruction
// without the bit later faults on MMIO, MMIOHandler services the fault via the
// signal frame (preserving x0-x30) and records accessed_mmio for future
// compilations.
inline constexpr bool ShouldEmitMmioAwareLoadStore32(
    uint16_t instr_flags, bool precise_load_clobber, bool live_accessed_mmio) {
  if (precise_load_clobber) {
    return (instr_flags & kLoadStoreFlagPossibleMmio) != 0u;
  }
  return live_accessed_mmio;
}

// LoopContextPromotionPass uses `clobbers_volatile_gprs` only to decide
// whether intra-block SSA intervals in the loop body can use volatile GPRs
// (x5-x13), raising the pinned callee-saved GPR cap from 3 to 5.
// Because RegisterAllocationPass is strictly intra-block and GuestToHostThunk
// preserves all callee-saved pinned GPRs (x22-x28), an OPCODE_CHECK_PREEMPT at
// the head of a block (before any non-fake value-producing instruction) has
// zero live volatile intervals crossing it and need not throttle the loop's
// pinned GPR budget.
inline constexpr bool LoopInstrClobbersVolatileGprs(
    bool instr_clobbers_volatile, bool is_check_preempt, bool at_block_head,
    bool precise_load_clobber) {
  if (!instr_clobbers_volatile) {
    return false;
  }
  if (precise_load_clobber && is_check_preempt && at_block_head) {
    return false;
  }
  return true;
}

}  // namespace volatile_clobber
}  // namespace passes
}  // namespace compiler
}  // namespace cpu
}  // namespace xe

#endif  // XENIA_CPU_COMPILER_PASSES_VOLATILE_GPR_CLOBBER_H_
