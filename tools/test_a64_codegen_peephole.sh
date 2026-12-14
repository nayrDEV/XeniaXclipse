#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/test_a64_codegen_peephole.cc" <<'EOF'
#include <cassert>
#include <cstdio>
#include <initializer_list>

#include "xenia/cpu/backend/a64/a64_codegen_peephole.h"

namespace ph = xe::cpu::backend::a64::peephole;
using xe::cpu::hir::Opcode;

static void TestZeroExtendElision() {
  // Known 32-bit WReg producers: elide mov wD, wD when dest == src.
  for (Opcode op : {xe::cpu::hir::OPCODE_LOAD, xe::cpu::hir::OPCODE_LOAD_OFFSET,
                    xe::cpu::hir::OPCODE_LOAD_CONTEXT,
                    xe::cpu::hir::OPCODE_LOAD_LOCAL,
                    xe::cpu::hir::OPCODE_BYTE_SWAP, xe::cpu::hir::OPCODE_ADD,
                    xe::cpu::hir::OPCODE_SUB, xe::cpu::hir::OPCODE_AND,
                    xe::cpu::hir::OPCODE_CAST, xe::cpu::hir::OPCODE_EXTRACT}) {
    assert(ph::IsKnownZeroExtended32Producer(op));
    assert(ph::CanElideZeroExtendI64I32(true, 5, 5, true, true, op));
    // Must not elide if disabled, different reg, non-I32, or no def.
    assert(!ph::CanElideZeroExtendI64I32(false, 5, 5, true, true, op));
    assert(!ph::CanElideZeroExtendI64I32(true, 6, 5, true, true, op));
    assert(!ph::CanElideZeroExtendI64I32(true, 5, 5, false, true, op));
    assert(!ph::CanElideZeroExtendI64I32(true, 5, 5, true, false, op));
  }

  // Strictly excluded producers (could carry dirty upper 32 bits).
  for (Opcode op :
       {xe::cpu::hir::OPCODE_TRUNCATE, xe::cpu::hir::OPCODE_ASSIGN,
        xe::cpu::hir::OPCODE_SELECT, xe::cpu::hir::OPCODE_LOAD_MMIO}) {
    assert(!ph::IsKnownZeroExtended32Producer(op));
    assert(!ph::CanElideZeroExtendI64I32(true, 5, 5, true, true, op));
  }
}

static void TestWordOnlyConsumers() {
  // Compares, branches, sign-extend, cast always read low 32 bits only.
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_COMPARE_EQ, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_COMPARE_ULT, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_BRANCH_TRUE, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_SIGN_EXTEND, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_CAST, false, false));

  // Stores only qualify when result is strictly the stored value (not address).
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE, false, true));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE_OFFSET, false, true));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE_OFFSET, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE_CONTEXT, false, true));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_STORE_LOCAL, false, true));

  // 32-bit ALU ops qualify only when dest is I32.
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_ADD, true, false));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_ADD, false, false));
  assert(ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_BYTE_SWAP, true, false));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_BYTE_SWAP, false, false));

  // Strictly excluded consumers (disjoint from ZERO_EXTEND / ASSIGN).
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_ZERO_EXTEND, true, true));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_ASSIGN, true, true));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_SELECT, true, true));
  assert(!ph::IsWordOnlyConsumer(xe::cpu::hir::OPCODE_CALL_INDIRECT, true, true));
}

static void TestPreferredRegisterCoalescing() {
  // Volatile -> volatile allowed when value can use volatile.
  assert(ph::CanCoalescePreferredRegister(true, true, false, true, true, true,
                                          false));
  // Volatile -> call-crossing value MUST be rejected.
  assert(!ph::CanCoalescePreferredRegister(true, true, false, true, true, false,
                                           true));
  // Callee-saved -> short value rejected for general ops (saves callee pool),
  // but allowed for copy-like ops (ZERO_EXTEND/TRUNCATE/ASSIGN) to elide mov.
  assert(!ph::CanCoalescePreferredRegister(true, true, false, true, false, true,
                                           false));
  assert(ph::CanCoalescePreferredRegister(true, true, false, true, false, true,
                                          true));
  // Callee-saved -> call-crossing value allowed.
  assert(ph::CanCoalescePreferredRegister(true, true, false, true, false, false,
                                          false));
  // Disabled, mismatched set, or busy register rejected.
  assert(!ph::CanCoalescePreferredRegister(false, true, false, true, true, true,
                                           true));
  assert(!ph::CanCoalescePreferredRegister(true, false, false, true, true, true,
                                           true));
  assert(!ph::CanCoalescePreferredRegister(true, true, true, true, true, true,
                                           true));
}

static void TestShiftAddMulDecomposition() {
  auto eval32 = [](uint32_t x, uint32_t imm) -> uint32_t {
    auto d = ph::TryDecomposeShiftAddMul(imm, 32);
    switch (d.kind) {
      case ph::MulConstKind::kIdentity:
        return x;
      case ph::MulConstKind::kNeg:
        return static_cast<uint32_t>(-x);
      case ph::MulConstKind::kAddLsl:
        return x + (x << d.shift1);
      case ph::MulConstKind::kLslSub:
        return (x << d.shift1) - x;
      case ph::MulConstKind::kAddLslThenLsl:
        return (x + (x << d.shift1)) << d.shift2;
      case ph::MulConstKind::kNone:
        return x * imm;
    }
    return 0;
  };
  auto eval64 = [](uint64_t x, uint64_t imm) -> uint64_t {
    auto d = ph::TryDecomposeShiftAddMul(imm, 64);
    switch (d.kind) {
      case ph::MulConstKind::kIdentity:
        return x;
      case ph::MulConstKind::kNeg:
        return static_cast<uint64_t>(-x);
      case ph::MulConstKind::kAddLsl:
        return x + (x << d.shift1);
      case ph::MulConstKind::kLslSub:
        return (x << d.shift1) - x;
      case ph::MulConstKind::kAddLslThenLsl:
        return (x + (x << d.shift1)) << d.shift2;
      case ph::MulConstKind::kNone:
        return x * imm;
    }
    return 0;
  };

  assert(ph::TryDecomposeShiftAddMul(0, 32).kind == ph::MulConstKind::kNone);
  assert(ph::TryDecomposeShiftAddMul(1, 32).kind == ph::MulConstKind::kIdentity);
  assert(ph::TryDecomposeShiftAddMul(0xFFFFFFFFu, 32).kind ==
         ph::MulConstKind::kNeg);
  assert(ph::TryDecomposeShiftAddMul(8, 32).kind == ph::MulConstKind::kNone);
  assert(ph::TryDecomposeShiftAddMul(3, 32).kind == ph::MulConstKind::kAddLsl);
  assert(ph::TryDecomposeShiftAddMul(5, 32).kind == ph::MulConstKind::kAddLsl);
  assert(ph::TryDecomposeShiftAddMul(9, 32).kind == ph::MulConstKind::kAddLsl);
  assert(ph::TryDecomposeShiftAddMul(7, 32).kind == ph::MulConstKind::kLslSub);
  assert(ph::TryDecomposeShiftAddMul(15, 32).kind == ph::MulConstKind::kLslSub);
  assert(ph::TryDecomposeShiftAddMul(6, 32).kind ==
         ph::MulConstKind::kAddLslThenLsl);
  assert(ph::TryDecomposeShiftAddMul(10, 32).kind ==
         ph::MulConstKind::kAddLslThenLsl);
  assert(ph::TryDecomposeShiftAddMul(12, 32).kind ==
         ph::MulConstKind::kAddLslThenLsl);
  assert(ph::TryDecomposeShiftAddMul(11, 32).kind == ph::MulConstKind::kNone);
  assert(ph::TryDecomposeShiftAddMul(13, 32).kind == ph::MulConstKind::kNone);
  assert(ph::TryDecomposeShiftAddMul(~uint64_t(0), 64).kind ==
         ph::MulConstKind::kNeg);
  assert(ph::TryDecomposeShiftAddMul((1ull << 63) + 1ull, 64).kind ==
         ph::MulConstKind::kAddLsl);

  const uint32_t xs32[] = {0u, 1u, 2u, 7u, 0x12345678u, 0x80000001u, 0xFFFFFFFFu};
  for (uint32_t imm = 0; imm <= 1024; ++imm) {
    for (uint32_t x : xs32) {
      assert(eval32(x, imm) == x * imm);
    }
  }
  for (uint32_t imm : {0x7FFFFFFFu, 0x80000001u, 0xFFFFFFFFu, 0xFFFFFFFEu,
                       0x00010001u, 0x0000FFFFu}) {
    for (uint32_t x : xs32) {
      assert(eval32(x, imm) == x * imm);
    }
  }
  const uint64_t xs64[] = {uint64_t(0), uint64_t(1),
                           uint64_t(0x123456789ABCDEF0ull), ~uint64_t(0)};
  const uint64_t imms64[] = {uint64_t(0),
                             uint64_t(1),
                             uint64_t(3),
                             uint64_t(5),
                             uint64_t(6),
                             uint64_t(7),
                             uint64_t(9),
                             uint64_t(10),
                             uint64_t(12),
                             uint64_t(15),
                             uint64_t(17),
                             uint64_t(18),
                             uint64_t(20),
                             uint64_t(31),
                             uint64_t(33),
                             (uint64_t(1) << 32) + 1,
                             (uint64_t(1) << 32) - 1,
                             (uint64_t(1) << 63) + 1,
                             ~uint64_t(0)};
  for (uint64_t imm : imms64) {
    for (uint64_t x : xs64) {
      assert(eval64(x, imm) == x * imm);
    }
  }
}

int main() {
  TestZeroExtendElision();
  TestWordOnlyConsumers();
  TestPreferredRegisterCoalescing();
  TestShiftAddMulDecomposition();
  std::printf("test_a64_codegen_peephole: ALL PASSED\n");
  return 0;
}
EOF

c++ -std=c++20 -O2 -Wall -Wextra -Werror \
    -fsanitize=address,undefined \
    -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
    "$TMP_DIR/test_a64_codegen_peephole.cc" \
    -o "$TMP_DIR/test_a64_codegen_peephole"

"$TMP_DIR/test_a64_codegen_peephole"
