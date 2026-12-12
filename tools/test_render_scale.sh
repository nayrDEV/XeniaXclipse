#!/usr/bin/env bash
# Host-side checks for the rational render scale (no Android/GPU required).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/render_scale_test.cc" <<'CPP'
#include <cassert>
#include <cmath>
#include "xenia/gpu/render_scale.h"

using xe::gpu::kRenderScale075;
using xe::gpu::kRenderScaleOne;

static_assert(kRenderScaleOne.IsOne());
static_assert(!kRenderScaleOne.IsDownscale());
static_assert(kRenderScale075.IsValid());
static_assert(kRenderScale075.IsDownscale());
static_assert(!kRenderScale075.IsOne());
static_assert(kRenderScale075.Apply(1280) == 960);
static_assert(kRenderScale075.Apply(720) == 540);
static_assert(kRenderScale075.Apply(80) == 60);
static_assert(kRenderScale075.Apply(16) == 12);
static_assert(kRenderScale075.Apply(1600) == 1200);
static_assert(kRenderScale075.Apply(1200) == 900);
static_assert(kRenderScale075.ToGuest(960) == 1280);
static_assert(kRenderScale075.ToGuest(540) == 720);
static_assert(kRenderScaleOne.Apply(1280) == 1280);
static_assert(kRenderScaleOne.Apply(720) == 720);
static_assert(kRenderScale075.ApplyCeil(1) == 1);
static_assert(kRenderScale075.ApplyCeil(4) == 3);
static_assert(kRenderScale075.ApplyCeil(5) == 4);
static_assert(kRenderScale075.ApplyCeil(1280) == 960);
static_assert(kRenderScale075.ApplyCeil(720) == 540);
static_assert(kRenderScaleOne.ApplyCeil(1) == 1);

int main() {
  assert(std::fabs(kRenderScale075.ToDouble() - 0.75) < 1e-9);
  assert(std::fabs(kRenderScale075.ToFloat() - 0.75f) < 1e-6f);
  assert(std::fabs(kRenderScale075.InverseFloat() - (4.0f / 3.0f)) < 1e-6f);
  assert(kRenderScale075.Apply(1) == 0);
  assert(!kRenderScale075.IsUpscale());
  return 0;
}
CPP

g++ -std=c++20 -Wall -Wextra -Werror \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP/render_scale_test.cc" -o "$TMP/render_scale_test"
"$TMP/render_scale_test"
echo "render_scale_test: ALL PASSED"
