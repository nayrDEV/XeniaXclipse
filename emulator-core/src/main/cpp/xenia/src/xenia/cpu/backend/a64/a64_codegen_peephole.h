/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_CPU_BACKEND_A64_A64_CODEGEN_PEEPHOLE_H_
#define XENIA_CPU_BACKEND_A64_A64_CODEGEN_PEEPHOLE_H_

#include <cstdint>

#include "xenia/cpu/hir/opcodes.h"

namespace xe {
namespace cpu {
namespace backend {
namespace a64 {
namespace peephole {

// Returns true when the A64 backend is proven to emit a 32-bit W-register
// destination write for an INT32_TYPE result of |opcode|. On ARMv8, any
// instruction writing a W-register architecturally zeroes bits [63:32] of the
// backing X-register, so a subsequent in-place ZERO_EXTEND(I32 -> I64) with
// dest == src1 is a pure no-op.
//
// Strictly excludes OPCODE_TRUNCATE (which may itself elide its self-move when
// all consumers read only 32 bits), OPCODE_ASSIGN, OPCODE_SELECT, and MMIO/
// atomic ops so stale upper-32 bits can never propagate.
constexpr bool IsKnownZeroExtended32Producer(hir::Opcode opcode) {
  switch (opcode) {
    case hir::OPCODE_LOAD:
    case hir::OPCODE_LOAD_OFFSET:
    case hir::OPCODE_LOAD_CONTEXT:
    case hir::OPCODE_LOAD_LOCAL:
    case hir::OPCODE_BYTE_SWAP:
    case hir::OPCODE_ADD:
    case hir::OPCODE_SUB:
    case hir::OPCODE_MUL:
    case hir::OPCODE_DIV:
    case hir::OPCODE_AND:
    case hir::OPCODE_OR:
    case hir::OPCODE_XOR:
    case hir::OPCODE_NOT:
    case hir::OPCODE_NEG:
    case hir::OPCODE_SHL:
    case hir::OPCODE_SHR:
    case hir::OPCODE_SHA:
    case hir::OPCODE_ROTATE_LEFT:
    case hir::OPCODE_ZERO_EXTEND:
    case hir::OPCODE_SIGN_EXTEND:
    case hir::OPCODE_CAST:
    case hir::OPCODE_EXTRACT:
      return true;
    default:
      return false;
  }
}

constexpr bool CanElideZeroExtendI64I32(bool enabled, uint32_t dest_reg,
                                        uint32_t src_reg, bool src_is_i32,
                                        bool has_def, hir::Opcode def_opcode) {
  return enabled && dest_reg == src_reg && src_is_i32 && has_def &&
         IsKnownZeroExtended32Producer(def_opcode);
}

// Returns true when an instruction consuming an INT32_TYPE value |result| from
// TRUNCATE(I64 -> I32) strictly reads only the low 32 bits (W-register) and
// never observes bits [63:32].
//
// Strictly excludes OPCODE_ZERO_EXTEND and OPCODE_ASSIGN so a truncated value
// with dirty upper 32 bits can never be promoted to 64 bits without clearing
// its high half.
constexpr bool IsWordOnlyConsumer(hir::Opcode consumer_opcode,
                                  bool dest_is_i32,
                                  bool used_only_as_store_value) {
  switch (consumer_opcode) {
    case hir::OPCODE_COMPARE_EQ:
    case hir::OPCODE_COMPARE_NE:
    case hir::OPCODE_COMPARE_SLT:
    case hir::OPCODE_COMPARE_SLE:
    case hir::OPCODE_COMPARE_SGT:
    case hir::OPCODE_COMPARE_SGE:
    case hir::OPCODE_COMPARE_ULT:
    case hir::OPCODE_COMPARE_ULE:
    case hir::OPCODE_COMPARE_UGT:
    case hir::OPCODE_COMPARE_UGE:
    case hir::OPCODE_BRANCH_TRUE:
    case hir::OPCODE_BRANCH_FALSE:
    case hir::OPCODE_SIGN_EXTEND:
      return true;
    case hir::OPCODE_STORE:
    case hir::OPCODE_STORE_OFFSET:
    case hir::OPCODE_STORE_CONTEXT:
    case hir::OPCODE_STORE_LOCAL:
      return used_only_as_store_value;
    case hir::OPCODE_CAST:
      // CAST(I32 -> F32) emits fmov sD, wS (32-bit read).
      return true;
    case hir::OPCODE_BYTE_SWAP:
    case hir::OPCODE_ADD:
    case hir::OPCODE_SUB:
    case hir::OPCODE_MUL:
    case hir::OPCODE_DIV:
    case hir::OPCODE_AND:
    case hir::OPCODE_OR:
    case hir::OPCODE_XOR:
    case hir::OPCODE_NOT:
    case hir::OPCODE_NEG:
    case hir::OPCODE_SHL:
    case hir::OPCODE_SHR:
    case hir::OPCODE_SHA:
    case hir::OPCODE_ROTATE_LEFT:
      return dest_is_i32;
    default:
      return false;
  }
}

// Returns true when an opcode benefits directly from dest == src1 register
// coalescing (can elide its move entirely when dest == src1).
constexpr bool IsCopyLikeCoalesceOpcode(hir::Opcode opcode) {
  switch (opcode) {
    case hir::OPCODE_ASSIGN:
    case hir::OPCODE_ZERO_EXTEND:
    case hir::OPCODE_TRUNCATE:
      return true;
    default:
      return false;
  }
}

// Policy for RegisterAllocationPass preferred-register coalescing on retiring
// src1 values. Preserves volatile-first allocation for general ops so short
// intervals do not consume callee-saved registers unnecessarily, while
// allowing copy-like ops (ASSIGN/ZERO_EXTEND/TRUNCATE) to coalesce freely when
// legal so the backend can elide the register-to-register move.
constexpr bool CanCoalescePreferredRegister(bool enabled, bool same_set,
                                            bool reg_in_use,
                                            bool set_has_volatile_mask,
                                            bool reg_is_volatile,
                                            bool value_can_use_volatile,
                                            bool is_copy_like_op) {
  if (!enabled || !same_set || reg_in_use) {
    return false;
  }
  if (reg_is_volatile && !value_can_use_volatile) {
    return false;
  }
  if (set_has_volatile_mask && !reg_is_volatile && value_can_use_volatile &&
      !is_copy_like_op) {
    return false;
  }
  return true;
}

}  // namespace peephole
}  // namespace a64
}  // namespace backend
}  // namespace cpu
}  // namespace xe

#endif  // XENIA_CPU_BACKEND_A64_A64_CODEGEN_PEEPHOLE_H_
