#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/test_memory_poll_park.cc" <<'EOF'
#include <cassert>
#include <cstdio>
#include <vector>

#include "xenia/cpu/compiler/passes/memory_poll_park_logic.h"

namespace mp = xe::cpu::compiler::passes::memory_poll_logic;

static void TestContextByteRangeOverlap() {
  std::vector<mp::ContextByteRange> stored = {{16, 24}, {64, 68}};
  // Exact match and sub-range overlap (e.g. 4-byte low/high half of 8-byte GPR).
  assert(mp::OverlapsStoredContextRange(stored, 16, 8));
  assert(mp::OverlapsStoredContextRange(stored, 16, 4));
  assert(mp::OverlapsStoredContextRange(stored, 20, 4));
  assert(mp::OverlapsStoredContextRange(stored, 12, 8));
  assert(mp::OverlapsStoredContextRange(stored, 23, 1));
  assert(mp::OverlapsStoredContextRange(stored, 64, 1));
  assert(mp::OverlapsStoredContextRange(stored, 66, 8));
  // Adjacent / disjoint ranges must NOT overlap.
  assert(!mp::OverlapsStoredContextRange(stored, 8, 8));
  assert(!mp::OverlapsStoredContextRange(stored, 24, 8));
  assert(!mp::OverlapsStoredContextRange(stored, 60, 4));
  assert(!mp::OverlapsStoredContextRange(stored, 68, 4));
  assert(!mp::OverlapsStoredContextRange(stored, 16, 0));
}

static void TestLoopAddressInvariance() {
  constexpr uint64_t kR3 = 0x18;   // 8-byte GPR
  constexpr uint64_t kR4 = 0x20;   // 8-byte GPR
  constexpr uint64_t kCtr = 0x110; // 8-byte CTR
  constexpr uint64_t kCr0 = 0x120; // 4-byte CR0

  // 1. Fixed-address GPU fence poll: while (*(volatile u32*)r3 == 0) {}
  //    r3 is read-only; cr0 is stored. Must be ACCEPTED (invariant address).
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kLoad, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kDataOp, 3, {2, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {3, 0, 0}, kCr0, 4},
    };
    assert(mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 2. Bounded fixed-address poll: while (*r3 == 0 && --ctr != 0) {}
  //    ctr mutates across iterations, but r3 does not. Must be ACCEPTED.
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kLoad, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kLoadContext, 3, {}, kCtr, 8},
        {mp::LoopOpKind::kDataOp, 4, {3, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {4, 0, 0}, kCtr, 8},
    };
    assert(mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 3. strlen / lbzu loop: r3 += 1; STORE_CONTEXT(r3); LOAD(r3)
  //    Must be REJECTED (prevents 140s boot stall under guest_scheduler=false).
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kDataOp, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {2, 0, 0}, kR3, 8},
        {mp::LoopOpKind::kLoad, 3, {2, 0, 0}, 0, 0},
    };
    assert(!mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 4. Post-increment scan: LOAD(r3) BEFORE r3 += 1; STORE_CONTEXT(r3).
  //    Pre-scan of STORE_CONTEXT catches mutation even when load precedes store!
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kLoad, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kDataOp, 3, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {3, 0, 0}, kR3, 8},
    };
    assert(!mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 5. Indexed array scan: base r3 invariant, index r4 mutated -> LOAD_OFFSET(r3, r4).
  //    Must be REJECTED.
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kLoadContext, 2, {}, kR4, 8},
        {mp::LoopOpKind::kDataOp, 3, {2, 0, 0}, 0, 0},  // offset = r4 << 2
        {mp::LoopOpKind::kLoadOffset, 4, {1, 3, 0}, 0, 0},
        {mp::LoopOpKind::kDataOp, 5, {2, 0, 0}, 0, 0},  // r4 + 1
        {mp::LoopOpKind::kStoreContext, 0, {5, 0, 0}, kR4, 8},
    };
    assert(!mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 6. Linked-list walk: node = node->next (LOAD(r3) stored back into r3).
  //    Must be REJECTED.
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3, 8},
        {mp::LoopOpKind::kLoad, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {2, 0, 0}, kR3, 8},
    };
    assert(!mp::ArePolledLoadAddressesLoopInvariant(ops));
  }

  // 7. Partial-width overlap: 32-bit LOAD_CONTEXT at kR3+4 overlaps 64-bit
  //    STORE_CONTEXT at kR3. Must be REJECTED.
  {
    std::vector<mp::LoopOp> ops = {
        {mp::LoopOpKind::kLoadContext, 1, {}, kR3 + 4, 4},
        {mp::LoopOpKind::kLoad, 2, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kDataOp, 3, {1, 0, 0}, 0, 0},
        {mp::LoopOpKind::kStoreContext, 0, {3, 0, 0}, kR3, 8},
    };
    assert(!mp::ArePolledLoadAddressesLoopInvariant(ops));
  }
}

int main() {
  TestContextByteRangeOverlap();
  TestLoopAddressInvariance();
  std::puts("test_memory_poll_park: ALL PASSED");
  return 0;
}
EOF

clang++ -std=c++20 -O2 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP_DIR/test_memory_poll_park.cc" -o "$TMP_DIR/test_memory_poll_park"
"$TMP_DIR/test_memory_poll_park"
