/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_CPU_PPC_PPC_CONTEXT_BARRIER_POLICY_H_
#define XENIA_CPU_PPC_PPC_CONTEXT_BARRIER_POLICY_H_

#include "xenia/cpu/ppc/ppc_opcode.h"

namespace xe {
namespace cpu {
namespace ppc {

// Returns true for PPC branch opcodes tagged PPCOpcodeType::kSync solely for
// save-state safepoint scanning (Processor::StepToGuestSafePoint).
constexpr bool IsBranchSyncOpcode(PPCOpcode opcode) {
  switch (opcode) {
    case PPCOpcode::bcx:
    case PPCOpcode::bx:
    case PPCOpcode::bclrx:
    case PPCOpcode::bcctrx:
      return true;
    default:
      return false;
  }
}

// Determines whether PPCHIRBuilder should emit an OPCODE_CONTEXT_BARRIER ahead
// of |opcode|.
//
// Architectural sync/system instructions (mfmsr, mtmsr, mtmsrd, sc) always
// keep their context barrier. PPC branch opcodes (bcx, bx, bclrx, bcctrx) do
// not themselves observe or mutate hidden context state:
//   - Intra-function branches emit BRANCH / BRANCH_TRUE / BRANCH_FALSE, whose
//     liveness and promotion rules are tracked explicitly by
//     ContextPromotionPass, DeadContextStoreEliminationPass, and
//     LoopContextPromotionPass.
//   - External calls and returns emit CALL* / RETURN* which carry
//     OPCODE_FLAG_VOLATILE, preserving all live context stores and invalidating
//     promoted values automatically.
//   - Emitting a ContextBarrier before every branch prevents CR load-forwarding
//     into bcx (breaking compare-branch fusion and DelayCountdownCollapsePass),
//     blocks cross-block dead context store elimination across branches, and
//     disqualifies virtually all natural loops in LoopContextPromotionPass.
//
// When debugging or forced to keep every context store (dynamic code / SEH
// fallback / explicit cvar), the barrier is retained conservatively.
constexpr bool ShouldEmitContextBarrierBeforeOpcode(PPCOpcode opcode,
                                                    bool is_sync_opcode,
                                                    bool omit_branch_barrier,
                                                    bool debug_mode,
                                                    bool store_all_context,
                                                    bool keep_context_stores) {
  if (!is_sync_opcode) {
    return false;
  }
  if (!omit_branch_barrier || debug_mode || store_all_context ||
      keep_context_stores) {
    return true;
  }
  return !IsBranchSyncOpcode(opcode);
}

}  // namespace ppc
}  // namespace cpu
}  // namespace xe

#endif  // XENIA_CPU_PPC_PPC_CONTEXT_BARRIER_POLICY_H_
