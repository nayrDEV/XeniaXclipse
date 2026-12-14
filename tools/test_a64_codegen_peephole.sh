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

int main() {
  TestZeroExtendElision();
  TestWordOnlyConsumers();
  TestPreferredRegisterCoalescing();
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
