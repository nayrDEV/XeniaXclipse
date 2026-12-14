#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/test_bit_range_ext.cc" <<'EOF'
#include <cassert>
#include <cstdint>
#include <cstdio>

#include "xenia/base/bit_range.h"

static void TestBlockRangeMask64() {
  for (uint32_t lo = 0; lo < 64; ++lo) {
    for (uint32_t hi = lo; hi < 64; ++hi) {
      uint64_t expected = 0;
      for (uint32_t b = lo; b <= hi; ++b) {
        expected |= (uint64_t(1) << b);
      }
      assert(xe::bit_range::BlockRangeMask64(lo, hi) == expected);
    }
  }
}

static void TestAllSetInRange64() {
  uint64_t bits[4] = {0, 0, 0, 0};
  // Set [10..200]
  for (uint32_t p = 10; p <= 200; ++p) {
    bits[p >> 6] |= (uint64_t(1) << (p & 63));
  }
  assert(xe::bit_range::AllSetInRange64(bits, 10, 10));
  assert(xe::bit_range::AllSetInRange64(bits, 10, 63));
  assert(xe::bit_range::AllSetInRange64(bits, 64, 127));
  assert(xe::bit_range::AllSetInRange64(bits, 10, 200));
  assert(!xe::bit_range::AllSetInRange64(bits, 9, 200));
  assert(!xe::bit_range::AllSetInRange64(bits, 10, 201));
  assert(!xe::bit_range::AllSetInRange64(bits, 0, 9));
  assert(!xe::bit_range::AllSetInRange64(bits, 201, 255));

  // Clear one bit in the middle of block 1.
  bits[1] &= ~(uint64_t(1) << 33);
  assert(!xe::bit_range::AllSetInRange64(bits, 10, 200));
  assert(xe::bit_range::AllSetInRange64(bits, 10, 64 + 32));
  assert(xe::bit_range::AllSetInRange64(bits, 64 + 34, 200));
}

int main() {
  TestBlockRangeMask64();
  TestAllSetInRange64();
  std::printf("test_bit_range_ext: ALL PASSED\n");
  return 0;
}
EOF

c++ -std=c++20 -O2 -fno-strict-aliasing -Wall -Wextra -Werror \
    -Wno-attributes -Wno-unused-function \
    -fsanitize=address,undefined \
    -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
    "$TMP_DIR/test_bit_range_ext.cc" \
    -o "$TMP_DIR/test_bit_range_ext"

"$TMP_DIR/test_bit_range_ext"
