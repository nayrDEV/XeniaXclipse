#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/quirk_hierarchy_test.cc" <<'EOF'
#include <cassert>
#include <iostream>
#include <string>
#include <unordered_map>

#include "xenia/engine_detect.h"
#include "xenia/quirk_hierarchy_logic.h"

using namespace xe::game_quirks;

namespace {

struct SimEnv {
  QuirkLayerPrecedence prec;
  std::unordered_map<std::string, std::string> defaults;
  std::unordered_map<std::string, std::string> values;

  void Init(std::initializer_list<std::pair<const char*, const char*>> defs) {
    prec.Reset();
    defaults.clear();
    values.clear();
    for (const auto& kv : defs) {
      defaults[kv.first] = kv.second;
      values[kv.first] = kv.second;
    }
  }

  // Simulates a user setting a non-default global value in xenia-canary.config.toml.
  void SetGlobal(const char* key, const char* val) { values[key] = val; }

  bool TryApply(const char* key, const char* val, QuirkLayer layer) {
    const bool at_default = values[key] == defaults[key];
    if (!prec.TryClaim(key, layer, at_default)) {
      return false;
    }
    values[key] = val;
    return true;
  }
};

}  // namespace

int main() {
  // 1. Default auto-detected engine (Layer 2) applies cleanly to an unlisted
  //    game on top of Layer 1 host defaults, without clobbering user global
  //    resolution/vsync preferences.
  {
    SimEnv env;
    env.Init({
        {"vulkan_texture_load_to_image", "false"},
        {"vulkan_shading_rate", "0"},
        {"spirv_ps_relaxed_precision", "0"},
        {"draw_resolution_scale_x", "1"},
    });
    env.SetGlobal("draw_resolution_scale_x", "2");

    // Layer 1 (host exact default)
    assert(env.TryApply("vulkan_texture_load_to_image", "true",
                        QuirkLayer::kLayer1HostDefault));
    // Layer 2 (auto-detected [ENG-UE3])
    assert(env.TryApply("vulkan_shading_rate", "1", QuirkLayer::kLayer2Engine));
    assert(env.TryApply("spirv_ps_relaxed_precision", "2",
                        QuirkLayer::kLayer2Engine));

    assert(env.values["vulkan_texture_load_to_image"] == "true");
    assert(env.values["vulkan_shading_rate"] == "1");
    assert(env.values["spirv_ps_relaxed_precision"] == "2");
    assert(env.values["draw_resolution_scale_x"] == "2");
  }

  // 2. Layer 3 (per-title exception) strictly beats Layer 2 (engine), whether
  //    Layer 3 runs BEFORE or AFTER Layer 2 (order invariance!).
  {
    // Order A: Layer 2 early fallback -> Layer 3 title override
    SimEnv a;
    a.Init({{"vulkan_shading_rate", "0"}, {"spirv_ps_relaxed_math", "0"}});
    assert(a.TryApply("vulkan_shading_rate", "1", QuirkLayer::kLayer2Engine));
    assert(a.TryApply("vulkan_shading_rate", "3", QuirkLayer::kLayer3Title));
    assert(a.TryApply("spirv_ps_relaxed_math", "9", QuirkLayer::kLayer3Title));
    // Late Layer 2 auto-detect must NOT downgrade Layer 3.
    assert(!a.TryApply("vulkan_shading_rate", "1", QuirkLayer::kLayer2Engine));
    assert(!a.TryApply("spirv_ps_relaxed_math", "0", QuirkLayer::kLayer2Engine));

    // Order B: Layer 3 runs first -> Layer 2 auto-detect runs later
    SimEnv b;
    b.Init({{"vulkan_shading_rate", "0"}, {"spirv_ps_relaxed_math", "0"}});
    assert(b.TryApply("vulkan_shading_rate", "3", QuirkLayer::kLayer3Title));
    assert(b.TryApply("spirv_ps_relaxed_math", "9", QuirkLayer::kLayer3Title));
    assert(!b.TryApply("vulkan_shading_rate", "1", QuirkLayer::kLayer2Engine));
    assert(!b.TryApply("spirv_ps_relaxed_math", "0", QuirkLayer::kLayer2Engine));

    assert(a.values == b.values);
    assert(a.values["vulkan_shading_rate"] == "3");
    assert(a.values["spirv_ps_relaxed_math"] == "9");
  }

  // 3. Layer 4 (user per-game config/<TITLEID>.config.toml) strictly beats
  //    Layers 1, 2, and 3 in every order.
  {
    SimEnv env;
    env.Init({
        {"vulkan_texture_load_to_image", "false"},
        {"vulkan_shading_rate", "0"},
        {"readback_resolve", "uma"},
    });

    // User per-game config sets explicit values.
    assert(env.TryApply("vulkan_texture_load_to_image", "false",
                        QuirkLayer::kLayer4UserGameConfig));
    assert(env.TryApply("vulkan_shading_rate", "0",
                        QuirkLayer::kLayer4UserGameConfig));
    assert(env.TryApply("readback_resolve", "fast",
                        QuirkLayer::kLayer4UserGameConfig));

    // Deferred Layer 1, auto-detected Layer 2, and deferred Layer 3 must all
    // be blocked by Layer 4.
    QuirkLayer blocker = QuirkLayer::kNone;
    assert(!env.prec.TryClaim("vulkan_texture_load_to_image",
                              QuirkLayer::kLayer1HostDefault, true, &blocker));
    assert(blocker == QuirkLayer::kLayer4UserGameConfig);

    assert(!env.prec.TryClaim("vulkan_shading_rate", QuirkLayer::kLayer2Engine,
                              true, &blocker));
    assert(blocker == QuirkLayer::kLayer4UserGameConfig);

    assert(!env.prec.TryClaim("readback_resolve", QuirkLayer::kLayer3Title,
                              true, &blocker));
    assert(blocker == QuirkLayer::kLayer4UserGameConfig);

    assert(env.values["vulkan_texture_load_to_image"] == "false");
    assert(env.values["vulkan_shading_rate"] == "0");
    assert(env.values["readback_resolve"] == "fast");
  }

  // 4. Layer 1 host exact default respects an explicit non-default global value.
  {
    SimEnv env;
    env.Init({{"texture_partial_reload", "false"}});
    env.SetGlobal("texture_partial_reload", "custom_global");
    assert(!env.TryApply("texture_partial_reload", "true",
                         QuirkLayer::kLayer1HostDefault));
    assert(env.values["texture_partial_reload"] == "custom_global");
    // Layer 2/3 can still apply an engine/title override when needed.
    assert(env.TryApply("texture_partial_reload", "true",
                        QuirkLayer::kLayer2Engine));
    assert(env.values["texture_partial_reload"] == "true");
  }

  std::cout << "quirk_hierarchy_test: ALL PASSED\n";
  return 0;
}
EOF

c++ -std=c++20 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP_DIR/quirk_hierarchy_test.cc" -o "$TMP_DIR/quirk_hierarchy_test"
"$TMP_DIR/quirk_hierarchy_test"
