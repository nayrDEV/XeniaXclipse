#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/test_shm_coalesce.cc" << 'EOF'
#include <cassert>
#include <cstdint>
#include <cstdio>

#include "xenia/gpu/shared_memory_coalesce.h"

using xe::gpu::shm_coalesce::CoalesceInvalidationSubblock;

int main() {
  // 1. Clean 16-page subblock (no stops): expands to full [0, 15].
  {
    auto [a, b] = CoalesceInvalidationSubblock(5, 5, 16, 0, 0);
    assert(a == 0 && b == 15);
  }
  // 2. Second subblock inside the same 64-page word: [16, 31].
  {
    auto [a, b] = CoalesceInvalidationSubblock(20, 20, 16, 0, 0);
    assert(a == 16 && b == 31);
  }
  // 3. Last subblock inside the word, faulting at bit 63 (no shift UB).
  {
    auto [a, b] = CoalesceInvalidationSubblock(63, 63, 16, 0, 0);
    assert(a == 48 && b == 63);
  }
  // 4. Texture-watched page directly adjacent before & after fault page 5:
  //    bits 4 and 6 set -> must stay strictly [5, 5].
  {
    const uint64_t stop = (uint64_t(1) << 4) | (uint64_t(1) << 6);
    auto [a, b] = CoalesceInvalidationSubblock(5, 5, 16, stop, stop);
    assert(a == 5 && b == 5);
  }
  // 5. Texture-watched pages at bits 2 and 11 -> expands to [3, 10].
  {
    const uint64_t stop = (uint64_t(1) << 2) | (uint64_t(1) << 11);
    auto [a, b] = CoalesceInvalidationSubblock(5, 5, 16, stop, stop);
    assert(a == 3 && b == 10);
  }
  // 6. Fault lands directly ON a texture-watched page (bit 20 set):
  //    must still invalidate page 20, without touching adjacent texture at 19/21.
  {
    const uint64_t stop = (uint64_t(1) << 19) | (uint64_t(1) << 20) | (uint64_t(1) << 21);
    auto [a, b] = CoalesceInvalidationSubblock(20, 20, 16, stop, stop);
    assert(a == 20 && b == 20);
  }
  // 7. Fault lands on texture-watched page 20, neighbors 16..19 and 21..31 free:
  //    can coalesce free non-texture neighbors while still invalidating 20.
  {
    const uint64_t stop = uint64_t(1) << 20;
    auto [a, b] = CoalesceInvalidationSubblock(20, 20, 16, stop, stop);
    assert(a == 16 && b == 31);
  }
  // 8. Subblock size 64 (full word) across high block index (page 1024 + offset).
  {
    const uint32_t base = 1024;
    const uint64_t stop = (uint64_t(1) << 10) | (uint64_t(1) << 60);
    auto [a, b] = CoalesceInvalidationSubblock(base + 30, base + 35, 64, stop, stop);
    assert(a == base + 11 && b == base + 59);
  }
  // 9. Subblock size 1 (no coalescing).
  {
    auto [a, b] = CoalesceInvalidationSubblock(100, 102, 1, 0, 0);
    assert(a == 100 && b == 102);
  }
  // 10. Multi-word initial range: block_first != block_last.
  {
    const uint64_t stop_first = uint64_t(1) << 50;
    const uint64_t stop_last = uint64_t(1) << 8;
    auto [a, b] = CoalesceInvalidationSubblock(60, 64 + 3, 16, stop_first, stop_last);
    assert(a == 51 && b == 64 + 7);
  }
  // 11. Exhaustive brute-force check over all subblock_pages in {1, 4, 16, 64}.
  for (uint32_t sb : {1u, 4u, 16u, 64u}) {
    const uint64_t pattern = 0xA500FF0012345678ULL;
    for (uint32_t p = 0; p < 64; ++p) {
      auto [a, b] = CoalesceInvalidationSubblock(p, p, sb, pattern, pattern);
      assert(a <= p && b >= p);
      assert((a & ~(sb - 1u)) == (p & ~(sb - 1u)));
      assert((b & ~(sb - 1u)) == (p & ~(sb - 1u)));
      for (uint32_t k = a; k < p; ++k) {
        assert(((pattern >> k) & 1u) == 0u);
      }
      for (uint32_t k = p + 1; k <= b; ++k) {
        assert(((pattern >> k) & 1u) == 0u);
      }
    }
  }

  std::puts("test_shm_coalesce: ALL PASSED");
  return 0;
}
EOF

c++ -std=c++20 -Wall -Wextra -Werror -fsanitize=address,undefined \
    -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
    "$TMP/test_shm_coalesce.cc" -o "$TMP/test_shm_coalesce"
"$TMP/test_shm_coalesce"
