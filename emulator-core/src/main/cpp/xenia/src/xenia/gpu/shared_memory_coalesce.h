/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_GPU_SHARED_MEMORY_COALESCE_H_
#define XENIA_GPU_SHARED_MEMORY_COALESCE_H_

#include <bit>
#include <cstdint>
#include <utility>

namespace xe {
namespace gpu {
namespace shm_coalesce {

// Expands a guest fault invalidation range [page_first, page_last] within its
// aligned `subblock_pages` (power of two in [1, 64]) boundary without crossing
// any stop-barrier page marked in `stop_before_word` (64-page bitmap word for
// `page_first >> 6`) or `stop_after_word` (64-page bitmap word for
// `page_last >> 6`) — such as GPU-written pages or texture-watched pages.
//
// Invariants:
// - Never shrinks the faulted range: returned `first <= page_first` and
//   `last >= page_last`, even when bits inside `[page_first, page_last]` are
//   themselves set in the stop words.
// - Never includes a page strictly before `page_first` whose bit is set in
//   `stop_before_word`.
// - Never includes a page strictly after `page_last` whose bit is set in
//   `stop_after_word`.
inline std::pair<uint32_t, uint32_t> CoalesceInvalidationSubblock(
    uint32_t page_first, uint32_t page_last, uint32_t subblock_pages,
    uint64_t stop_before_word, uint64_t stop_after_word) {
  if (subblock_pages <= 1u) {
    return {page_first, page_last};
  }
  const uint32_t subblock_mask = subblock_pages - 1u;
  const uint32_t offset_in_subblock = page_first & subblock_mask;
  if (offset_in_subblock != 0u) {
    const uint32_t subblock_base_in_word = (page_first & 63u) & ~subblock_mask;
    const uint64_t stop_before =
        (stop_before_word >> subblock_base_in_word) &
        ((uint64_t(1) << offset_in_subblock) - 1u);
    page_first = (page_first & ~uint32_t(63u)) + subblock_base_in_word +
                 static_cast<uint32_t>(64 - std::countl_zero(stop_before));
  }
  const uint32_t offset_last = page_last & subblock_mask;
  if (offset_last != subblock_mask) {
    const uint32_t rem = subblock_mask - offset_last;
    uint64_t stop_after = stop_after_word >> ((page_last & 63u) + 1u);
    stop_after |= uint64_t(1) << rem;
    page_last += static_cast<uint32_t>(std::countr_zero(stop_after));
  }
  return {page_first, page_last};
}

}  // namespace shm_coalesce
}  // namespace gpu
}  // namespace xe

#endif  // XENIA_GPU_SHARED_MEMORY_COALESCE_H_
