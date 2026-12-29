#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/emulator-core/src/main/cpp/xenia/src"
TMP_CPP="/tmp/test_resolve_copy_and_vrs.cc"
OUT="/tmp/test_resolve_copy_and_vrs"

cat > "$TMP_CPP" << 'EOF'
#include <cassert>
#include <cstdio>
#include "xenia/gpu/vulkan/in_pass_resolve_logic.h"
#include "xenia/gpu/vulkan/thermal_vrs_controller.h"

using namespace xe::gpu::vulkan;
using namespace xe::gpu::vulkan::resolve_opts;

static void TestDirectResolveCopyImage() {
  // Happy path: 1x color texture-only fast resolve into promoted texture.
  assert(CanUseDirectResolveCopyImage(
      /*copy_image_enabled=*/true, /*color_texture_only=*/true,
      /*resolve_is_depth=*/false, /*draw_resolution_scaled=*/false,
      /*host_render_scale_downscale=*/false, /*copy_shader_is_fast=*/true,
      /*has_dest_texture=*/true, /*source_count=*/1u, /*source_is_2x2=*/false,
      /*source_is_1x_or_single_sample_storage=*/true,
      /*source_has_conversion_or_scale_flags=*/false,
      /*copy_dest_swap=*/false, /*copy_dest_exp_bias=*/false,
      /*copy_dest_array=*/false));

  // Reject every single negative guard independently.
  assert(!CanUseDirectResolveCopyImage(false, true, false, false, false, true, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, false, false, false, false, true, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, true, false, false, true, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, true, false, true, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, true, true, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, false, true, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, false, 1, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 0, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 2, false, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, true, true, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, false, false, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, true, true, false, false, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, true, false, true, false, false));
  assert(CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, true, false, true, false, false, /*allow_rb_swap_via_view=*/true));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, true, false, false, true, false));
  assert(!CanUseDirectResolveCopyImage(true, true, false, false, false, true, true, 1, false, true, false, false, false, true));

  // SwapRedBlueHostSwizzle: exact involution swapping R(0)<->B(2), preserving
  // G(1), A(3), ZERO(4), ONE(5).
  constexpr uint32_t kRGBA = (0u << 0) | (1u << 3) | (2u << 6) | (3u << 9);
  constexpr uint32_t kBGRA = (2u << 0) | (1u << 3) | (0u << 6) | (3u << 9);
  assert(SwapRedBlueHostSwizzle(kRGBA) == kBGRA);
  assert(SwapRedBlueHostSwizzle(kBGRA) == kRGBA);
  constexpr uint32_t kRRRR = (0u << 0) | (0u << 3) | (0u << 6) | (5u << 9);
  constexpr uint32_t kBBB1 = (2u << 0) | (2u << 3) | (2u << 6) | (5u << 9);
  assert(SwapRedBlueHostSwizzle(kRRRR) == kBBB1);
  assert(SwapRedBlueHostSwizzle(kBBB1) == kRRRR);
  constexpr uint32_t kConst = (4u << 0) | (5u << 3) | (1u << 6) | (3u << 9);
  assert(SwapRedBlueHostSwizzle(kConst) == kConst);
  for (uint32_t s = 0; s < 4096u; ++s) {
    assert(SwapRedBlueHostSwizzle(SwapRedBlueHostSwizzle(s)) == s);
  }

  // Swapped-RB copy consistency guards.
  assert(CanDirectResolveCopyImageApplySwappedRB(true, true, true, true, false, false));
  assert(CanDirectResolveCopyImageApplySwappedRB(true, true, true, false, true, false));
  assert(CanDirectResolveCopyImageApplySwappedRB(true, true, true, false, false, true));
  assert(!CanDirectResolveCopyImageApplySwappedRB(true, true, true, false, false, false));
  assert(!CanDirectResolveCopyImageApplySwappedRB(true, false, true, true, false, false));
  assert(!CanDirectResolveCopyImageApplySwappedRB(true, true, false, true, false, false));
  assert(CanDirectResolveCopyImageApplySwappedRB(false, false, false, true, false, true));
  assert(CanDirectResolveCopyImageApplySwappedRB(false, false, false, false, false, false));
  assert(!CanDirectResolveCopyImageApplySwappedRB(false, true, true, false, false, true));
}

static void Test1x3dVrs() {
  // 3D depth-tested triangle draw with color write and no depth write / kill.
  assert(Is1xDrawEligibleFor3dVrs(true, true, false, 0xFu, false, false, false));

  // Guard rejects disabled cvar, 2D/UI (!z_enable), kRectangleList, depth-only
  // (color_mask == 0), shader depth write, alpha-test kills_pixels, memexport.
  assert(!Is1xDrawEligibleFor3dVrs(false, true, false, 0xFu, false, false, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, false, false, 0xFu, false, false, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, true, true, 0xFu, false, false, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, true, false, 0u, false, false, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, true, false, 0xFu, true, false, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, true, false, 0xFu, false, true, false));
  assert(!Is1xDrawEligibleFor3dVrs(true, true, false, 0xFu, false, false, true));

  // SelectDrawShadingRate backwards compatibility: 1x blocked unless allow_1x_rt.
  assert(SelectDrawShadingRate(1, false, 0, /*is_1x_rt=*/true, false, 2, 2) == 0u);
  assert(SelectDrawShadingRate(1, false, 0, /*is_1x_rt=*/true, false, 2, 2,
                               /*allow_1x_rt=*/true) == 1u);
  assert(SelectDrawShadingRate(3, false, 0, /*is_1x_rt=*/true, false, 2, 1,
                               /*allow_1x_rt=*/true) == 1u);
  assert(SelectDrawShadingRate(1, false, 0, /*is_1x_rt=*/true,
                               /*memexport=*/true, 2, 2, true) == 0u);
}

static void TestDepthCopyImageAndBlit7e3() {
  constexpr uint32_t kD24S8 = 0u;
  constexpr uint32_t kD24FS8 = 1u;
  constexpr uint32_t kTex24_8 = 22u;
  constexpr uint32_t kTex24_8_Float = 23u;
  constexpr uint32_t kTex8888 = 6u;

  // Depth format matching: kD24S8 <-> k_24_8 ONLY (kD24FS8 is stored scaled
  // 0.5x in host D32_SFLOAT and requires * 2.0f during compute resolve).
  assert(DoDepthResolveAndTextureFormatsMatch(kD24S8, kTex24_8, kD24S8, kD24FS8,
                                              kTex24_8, kTex24_8_Float));
  assert(!DoDepthResolveAndTextureFormatsMatch(kD24FS8, kTex24_8_Float, kD24S8,
                                               kD24FS8, kTex24_8,
                                               kTex24_8_Float));
  assert(!DoDepthResolveAndTextureFormatsMatch(kD24S8, kTex24_8_Float, kD24S8,
                                               kD24FS8, kTex24_8,
                                               kTex24_8_Float));
  assert(!DoDepthResolveAndTextureFormatsMatch(kD24FS8, kTex24_8, kD24S8,
                                               kD24FS8, kTex24_8,
                                               kTex24_8_Float));
  assert(!DoDepthResolveAndTextureFormatsMatch(kD24S8, kTex8888, kD24S8,
                                               kD24FS8, kTex24_8,
                                               kTex24_8_Float));
  assert(!DoDepthResolveAndTextureFormatsMatch(kD24FS8, kTex8888, kD24S8,
                                               kD24FS8, kTex24_8,
                                               kTex24_8_Float));

  // Direct hardware depth vkCmdCopyImage happy path + independent negative guards.
  assert(CanUseDirectResolveDepthCopyImage(
      /*depth_copy_image_enabled=*/true, /*depth_texture_only=*/true,
      /*resolve_is_depth=*/true, /*draw_resolution_scaled=*/false,
      /*host_render_scale_downscale=*/false, /*has_dest_texture=*/true,
      /*dest_is_depth_copy_only=*/true, /*source_count=*/1u,
      /*source_is_2x2=*/false, /*source_is_1x_or_sss=*/true,
      /*copy_dest_array=*/false, /*fill_half_pixel_offset=*/false,
      /*format_matches=*/true));
  assert(!CanUseDirectResolveDepthCopyImage(false, true, true, false, false, true, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, false, true, false, false, true, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, false, false, false, true, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, true, false, true, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, true, true, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, false, true, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, false, 1, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 0, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 2, false, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 1, true, true, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 1, false, false, false, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 1, false, true, true, false, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 1, false, true, false, true, true));
  assert(!CanUseDirectResolveDepthCopyImage(true, true, true, false, false, true, true, 1, false, true, false, false, false));

  // Direct hardware 7e3 B10G11R11 -> RGBA16F vkCmdBlitImage happy path + guards.
  assert(CanUseDirectResolveBlit7e3ToRgba16F(
      /*copy_image_enabled=*/true, /*color_texture_only=*/true,
      /*resolve_is_depth=*/false, /*draw_resolution_scaled=*/false,
      /*host_render_scale_downscale=*/false, /*has_dest_texture=*/true,
      /*source_count=*/1u, /*source_is_2x2=*/false,
      /*source_is_1x_or_sss=*/true, /*source_has_conv_flags=*/false,
      /*copy_dest_swap=*/false, /*copy_dest_exp_bias=*/false,
      /*copy_dest_array=*/false, /*src_is_b10g11r11=*/true,
      /*dest_is_rgba16f_texture=*/true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(false, true, false, false, false, true, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, false, false, false, false, true, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, true, false, false, true, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, true, false, true, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, true, true, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, false, 1, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 2, false, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, true, true, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, false, false, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, true, false, false, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, true, false, false, true, true));
  assert(CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, true, false, false, true, true, /*allow_rb_swap_via_view=*/true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, false, true, false, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, false, false, true, true, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, false, false, false, false, true));
  assert(!CanUseDirectResolveBlit7e3ToRgba16F(true, true, false, false, false, true, 1, false, true, false, false, false, false, true, false));
}

int main() {
  TestDirectResolveCopyImage();
  Test1x3dVrs();
  TestDepthCopyImageAndBlit7e3();
  std::puts("test_resolve_copy_and_vrs: ALL PASSED");
  return 0;
}
EOF

clang++ -std=c++20 -O2 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -I"$SRC" "$TMP_CPP" -o "$OUT"
"$OUT"
rm -f "$TMP_CPP" "$OUT"
