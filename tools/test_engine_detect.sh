#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/engine_detect_test.cc" <<'EOF'
#include <cassert>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <string>
#include <vector>

#include "xenia/engine_detect.h"

using namespace xe::game_quirks;

static std::vector<uint8_t> MakeUtf16Be(std::string_view s) {
  std::vector<uint8_t> out;
  out.reserve(s.size() * 2 + 8);
  out.push_back(0xDE);
  out.push_back(0xAD);
  for (char c : s) {
    out.push_back(0x00);
    out.push_back(static_cast<uint8_t>(c));
  }
  out.push_back(0x00);
  out.push_back(0x00);
  return out;
}

int main() {
  // 1. Source Engine via XEX header token (case-insensitive)
  {
    std::string_view tokens[] = {"xam.xex", "xboxkrnl.exe", "TIER0_360.DLL"};
    EngineProbeInput in;
    in.tokens = tokens;
    in.token_count = 3;
    auto res = DetectEngine(in);
    assert(res.detected());
    assert(res.engine == GameEngine::kSource);
    assert(std::string_view(GameEngineName(res.engine)) == "Source Engine");
  }

  // 2. XNA via static library name
  {
    std::string_view tokens[] = {"XAPILIB", "XNAGSFW", "D3D9LTCG"};
    EngineProbeInput in;
    in.tokens = tokens;
    in.token_count = 3;
    auto res = DetectEngine(in);
    assert(res.detected());
    assert(res.engine == GameEngine::kXna);
  }

  // 3. Unreal Engine 3 via UTF-16BE wide string in .rdata (Xbox 360 PPC)
  {
    auto wide = MakeUtf16Be("WarGame\\CookedXenon\\Startup.xxx");
    BinaryRegionView regions[] = {{wide.data(), wide.size(), ".rdata"}};
    EngineProbeInput in;
    in.regions = regions;
    in.region_count = 1;
    auto res = DetectEngine(in);
    assert(res.detected());
    assert(res.engine == GameEngine::kUnrealEngine3);
    assert(std::string_view(res.matched_token) == "CookedXenon");
  }

  // 4. Unreal Engine 3 via ASCII string in .rdata
  {
    const char blob[] = "\0\0UnrealEngine3_Xbox360\0";
    BinaryRegionView regions[] = {
        {reinterpret_cast<const uint8_t*>(blob), sizeof(blob), ".rdata"}};
    EngineProbeInput in;
    in.regions = regions;
    in.region_count = 1;
    auto res = DetectEngine(in);
    assert(res.detected());
    assert(res.engine == GameEngine::kUnrealEngine3);
  }

  // 5. Unity, MT Framework, CryEngine, RAGE (+ unique profile codes)
  {
    struct Case {
      const char* payload;
      GameEngine expected;
      const char* expected_code;
    };
    const Case cases[] = {
        {"prefix_UnityPlayer_suffix", GameEngine::kUnity, "ENG-UNI"},
        {"capcom_MtPropertyList_v2", GameEngine::kMtFramework, "ENG-MTF"},
        {"capcom_MtSerializer_bin", GameEngine::kMtFramework, "ENG-MTF"},
        {"capcom_MtDti_table", GameEngine::kMtFramework, "ENG-MTF"},
        {"bin\\CryRenderD3D9.dll", GameEngine::kCryEngine, "ENG-CRY"},
        {"rockstar_rage::grcDevice_init", GameEngine::kRage, "ENG-RAGE"},
        {"ioi_ZRenderDevice_create", GameEngine::kGlacier, "ENG-GLC"},
        {"ioi_ZEngineDataBase_load", GameEngine::kGlacier, "ENG-GLC"},
        {"ioi_ZGeomBuffer_alloc", GameEngine::kGlacier, "ENG-GLC"},
        {"hitman_ZResourceManager_init", GameEngine::kGlacier, "ENG-GLC"},
        {"hitman_ZHM5MainCamera_update", GameEngine::kGlacier, "ENG-GLC"},
    };
    for (const auto& c : cases) {
      BinaryRegionView regions[] = {
          {reinterpret_cast<const uint8_t*>(c.payload), std::strlen(c.payload),
           ".rdata"}};
      EngineProbeInput in;
      in.regions = regions;
      in.region_count = 1;
      auto res = DetectEngine(in);
      assert(res.detected());
      assert(res.engine == c.expected);
      assert(std::string_view(GameEngineCode(res.engine)) == c.expected_code);
    }
    assert(std::string_view(GameEngineCode(GameEngine::kSource)) == "ENG-SRC");
    assert(std::string_view(GameEngineCode(GameEngine::kUnrealEngine3)) == "ENG-UE3");
    assert(std::string_view(GameEngineCode(GameEngine::kXna)) == "ENG-XNA");
    assert(std::string_view(GameEngineCode(GameEngine::kGlacier)) == "ENG-GLC");
    assert(std::string_view(GameEngineName(GameEngine::kGlacier)) ==
           "Glacier Engine");
    assert(std::string_view(GameEngineCode(GameEngine::kUnknown)) == "ENG-UNK");
    bool has_native_xenon_probe = false;
    bool has_glacier_probe = false;
    for (const auto& p : kEngineVfsProbes) {
      if (p.engine == GameEngine::kMtFramework &&
          std::string_view(p.vfs_path) == "GAME:\\nativeXenon") {
        has_native_xenon_probe = true;
      }
      if (p.engine == GameEngine::kGlacier &&
          std::string_view(p.vfs_path) == "GAME:\\XBox2_Def.str") {
        has_glacier_probe = true;
      }
    }
    assert(has_native_xenon_probe);
    assert(has_glacier_probe);
  }

  // 6. Proprietary / Unknown engine must NEVER false-positive
  {
    std::string_view tokens[] = {"xam.xex", "xboxkrnl.exe", "D3D9LTCG",
                                 "XGRAPHC", "LIBCMT"};
    const char payload[] =
        "Need for Speed Most Wanted EA Black Box EAGL Speed.exe";
    BinaryRegionView regions[] = {
        {reinterpret_cast<const uint8_t*>(payload), sizeof(payload), ".rdata"}};
    EngineProbeInput in;
    in.tokens = tokens;
    in.token_count = 5;
    in.regions = regions;
    in.region_count = 1;
    auto res = DetectEngine(in);
    assert(!res.detected());
    assert(res.engine == GameEngine::kUnknown);
  }

  // 7. Boundary / empty inputs must stay safe
  {
    EngineProbeInput empty;
    assert(!DetectEngine(empty).detected());
    const uint8_t tiny[2] = {0x00, 'U'};
    assert(!DetectEngineFromBinaryRegion(tiny, sizeof(tiny), ".rdata")
                .detected());
    assert(!DetectEngineFromBinaryRegion(nullptr, 128, ".rdata").detected());
  }

  // 8. UTF-16BE exact-length buffer boundary check (no OOB read)
  {
    const uint8_t exact[] = {0x00, 'C', 0x00, 'o', 0x00, 'o', 0x00, 'k',
                             0x00, 'e', 0x00, 'd', 0x00, 'X', 0x00, 'e',
                             0x00, 'n', 0x00, 'o', 0x00, 'n'};
    auto res = DetectEngineFromBinaryRegion(exact, sizeof(exact), ".rdata");
    assert(res.detected());
    assert(res.engine == GameEngine::kUnrealEngine3);
  }

  std::cout << "engine_detect_test: ALL PASSED\n";
  return 0;
}
EOF

c++ -std=c++20 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP_DIR/engine_detect_test.cc" -o "$TMP_DIR/engine_detect_test"
"$TMP_DIR/engine_detect_test"
