// SPDX-License-Identifier: WTFPL
#pragma once

#include <cstdint>

namespace xe {
namespace gpu {

// Host render scale relative to the guest resolution, as an exact rational.
// The guest always renders at its native resolution (for example 1280x720);
// the host render targets may be smaller (960x540 = 3/4) and the resolve
// upscales back to the guest size.
//
// 3/4 is the only useful downscale that keeps the Xbox 360 EDRAM tile grid
// integral: 80 * 3/4 = 60 and 16 * 3/4 = 12.
struct RenderScale {
  uint32_t numerator = 1;
  uint32_t denominator = 1;

  constexpr bool IsValid() const {
    return numerator != 0 && denominator != 0;
  }
  constexpr bool IsOne() const {
    return numerator == denominator;
  }
  constexpr bool IsDownscale() const {
    return numerator < denominator;
  }
  constexpr bool IsUpscale() const {
    return numerator > denominator;
  }

  // Converts a dimension in guest pixels to host pixels, rounding down. All
  // callers must use the same rounding so image extents and tile sizes agree.
  constexpr uint32_t Apply(uint32_t guest_pixels) const {
    return uint64_t(guest_pixels) * uint64_t(numerator) /
           uint64_t(denominator);
  }

  // Host pixel -> guest pixel (used by screen-position shaders).
  constexpr uint32_t ToGuest(uint32_t host_pixels) const {
    return uint64_t(host_pixels) * uint64_t(denominator) /
           uint64_t(numerator);
  }

  constexpr double ToDouble() const {
    return double(numerator) / double(denominator);
  }
};

inline constexpr RenderScale kRenderScaleOne{1u, 1u};
inline constexpr RenderScale kRenderScale075{3u, 4u};

}  // namespace gpu
}  // namespace xe
