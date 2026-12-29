// SPDX-License-Identifier: WTFPL
#ifndef XENIA_ENGINE_DETECT_H_
#define XENIA_ENGINE_DETECT_H_

#include <cctype>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string_view>

namespace xe {
namespace game_quirks {

enum class GameEngine : uint8_t {
  kUnknown = 0,
  kSource = 1,
  kUnrealEngine3 = 2,
  kXna = 3,
  kUnity = 4,
  kMtFramework = 5,
  kCryEngine = 6,
  kRage = 7,
  kGlacier = 8,
};

inline constexpr const char* GameEngineName(GameEngine engine) {
  switch (engine) {
    case GameEngine::kSource:
      return "Source Engine";
    case GameEngine::kUnrealEngine3:
      return "Unreal Engine 3";
    case GameEngine::kXna:
      return "XNA Framework";
    case GameEngine::kUnity:
      return "Unity";
    case GameEngine::kMtFramework:
      return "MT Framework";
    case GameEngine::kCryEngine:
      return "CryEngine";
    case GameEngine::kRage:
      return "RAGE";
    case GameEngine::kGlacier:
      return "Glacier Engine";
    case GameEngine::kUnknown:
    default:
      return "Unknown";
  }
}

// Short unique config profile code per engine (logged at boot & used to track
// which Layer-2 profile is active for a given title).
inline constexpr const char* GameEngineCode(GameEngine engine) {
  switch (engine) {
    case GameEngine::kSource:
      return "ENG-SRC";
    case GameEngine::kUnrealEngine3:
      return "ENG-UE3";
    case GameEngine::kXna:
      return "ENG-XNA";
    case GameEngine::kUnity:
      return "ENG-UNI";
    case GameEngine::kMtFramework:
      return "ENG-MTF";
    case GameEngine::kCryEngine:
      return "ENG-CRY";
    case GameEngine::kRage:
      return "ENG-RAGE";
    case GameEngine::kGlacier:
      return "ENG-GLC";
    case GameEngine::kUnknown:
    default:
      return "ENG-UNK";
  }
}

struct EngineDetectionResult {
  GameEngine engine = GameEngine::kUnknown;
  const char* matched_token = nullptr;
  const char* source = nullptr;

  bool detected() const { return engine != GameEngine::kUnknown; }
};

struct EngineVfsProbe {
  GameEngine engine;
  const char* vfs_path;
};

// Lightweight VFS marker paths probed on GAME:\ (zero file reads, O(1) lookup).
inline constexpr EngineVfsProbe kEngineVfsProbes[] = {
    {GameEngine::kSource, "GAME:\\bin\\tier0_360.dll"},
    {GameEngine::kSource, "GAME:\\tier0_360.dll"},
    {GameEngine::kSource, "GAME:\\bin\\engine_360.dll"},
    {GameEngine::kSource, "GAME:\\bin\\shaderapidx9_360.dll"},
    {GameEngine::kUnrealEngine3, "GAME:\\Engine\\Config\\BaseEngine.ini"},
    {GameEngine::kUnrealEngine3, "GAME:\\Xbox360TOC.txt"},
    {GameEngine::kMtFramework, "GAME:\\nativeXenon"},
    {GameEngine::kGlacier, "GAME:\\XBox2_Def.str"},
    {GameEngine::kGlacier, "GAME:\\scenes\\AllLevels"},
    {GameEngine::kGlacier, "GAME:\\scenes\\frontend.WHD"},
    {GameEngine::kGlacier, "GAME:\\runtime\\common"},
    {GameEngine::kGlacier, "GAME:\\Scenes\\HitmanBloodMoney"},
};

struct EngineTokenSignature {
  GameEngine engine;
  const char* token;
};

// Matched case-insensitively against XEX import libraries, static libraries,
// and original PE module names.
inline constexpr EngineTokenSignature kEngineTokenSignatures[] = {
    {GameEngine::kSource, "tier0_360.dll"},
    {GameEngine::kSource, "vstdlib_360.dll"},
    {GameEngine::kSource, "shaderapidx9_360.dll"},
    {GameEngine::kSource, "vguimatsurface_360.dll"},
    {GameEngine::kSource, "AppChooser_360.dll"},
    {GameEngine::kXna, "XNAGSFW"},
    {GameEngine::kXna, "XNAFX"},
    {GameEngine::kXna, "Microsoft.Xna.Framework"},
};

struct EngineBinarySignature {
  GameEngine engine;
  const char* token;
  // Xbox 360 PPC builds of UE3/XNA store wide string literals in UTF-16BE.
  bool match_utf16be;
};

// High-specificity binary markers scanned in decompressed PE .rdata / .data.
inline constexpr EngineBinarySignature kEngineBinarySignatures[] = {
    {GameEngine::kSource, "tier0_360.dll", false},
    {GameEngine::kSource, "vstdlib_360.dll", false},
    {GameEngine::kSource, "shaderapidx9_360.dll", false},
    {GameEngine::kSource, "vguimatsurface_360.dll", false},
    {GameEngine::kSource, "AppChooser_360.dll", false},
    {GameEngine::kUnrealEngine3, "UnrealEngine3", true},
    {GameEngine::kUnrealEngine3, "CookedXenon", true},
    {GameEngine::kUnrealEngine3, "FSceneRenderer", true},
    {GameEngine::kUnrealEngine3, "GUseTilingCode", true},
    {GameEngine::kUnrealEngine3, "UnrealEdEngine", true},
    {GameEngine::kXna, "Microsoft.Xna.Framework", true},
    {GameEngine::kUnity, "UnityPlayer", false},
    {GameEngine::kUnity, "UnityEngine.CoreModule", false},
    {GameEngine::kUnity, "UnityEngine.dll", false},
    {GameEngine::kMtFramework, "MT Framework", false},
    {GameEngine::kMtFramework, "MtPropertyList", false},
    {GameEngine::kMtFramework, "MtSerializer", false},
    {GameEngine::kMtFramework, "MtDti", false},
    {GameEngine::kCryEngine, "CryRenderD3D9", false},
    {GameEngine::kCryEngine, "CrySystem.dll", false},
    {GameEngine::kCryEngine, "CryEngine", false},
    {GameEngine::kRage, "rage::grcDevice", false},
    {GameEngine::kRage, "grcTextureXenon", false},
    {GameEngine::kRage, "rage::phInst", false},
    {GameEngine::kGlacier, "ZRenderDevice", false},
    {GameEngine::kGlacier, "ZEngineDataBase", false},
    {GameEngine::kGlacier, "ZGeomBuffer", false},
    {GameEngine::kGlacier, "ZDirect3DDevice", false},
    {GameEngine::kGlacier, "ZResourceManager", false},
    {GameEngine::kGlacier, "ZRenderManager", false},
    {GameEngine::kGlacier, "ZHM5MainCamera", false},
};

// Cap scan volume per PE section to keep boot overhead strictly bounded (~1-2ms).
inline constexpr size_t kMaxEngineScanBytesPerSection = 8u * 1024u * 1024u;

inline bool ContainsCaseInsensitive(std::string_view haystack,
                                    std::string_view needle) {
  if (needle.empty() || haystack.size() < needle.size()) {
    return false;
  }
  const size_t limit = haystack.size() - needle.size();
  for (size_t i = 0; i <= limit; ++i) {
    size_t j = 0;
    while (j < needle.size() &&
           std::tolower(static_cast<unsigned char>(haystack[i + j])) ==
               std::tolower(static_cast<unsigned char>(needle[j]))) {
      ++j;
    }
    if (j == needle.size()) {
      return true;
    }
  }
  return false;
}

inline bool ContainsAsciiBytes(const uint8_t* data, size_t size,
                               std::string_view needle) {
  if (!data || needle.empty() || size < needle.size()) {
    return false;
  }
  const uint8_t first = static_cast<uint8_t>(needle[0]);
  const size_t nlen = needle.size();
  const uint8_t* cur = data;
  const uint8_t* end = data + (size - nlen + 1);
  while (cur < end) {
    const void* found =
        std::memchr(cur, first, static_cast<size_t>(end - cur));
    if (!found) {
      return false;
    }
    const auto* pos = static_cast<const uint8_t*>(found);
    if (std::memcmp(pos, needle.data(), nlen) == 0) {
      return true;
    }
    cur = pos + 1;
  }
  return false;
}

inline bool ContainsUtf16BeAsciiBytes(const uint8_t* data, size_t size,
                                      std::string_view needle) {
  if (!data || needle.empty()) {
    return false;
  }
  const size_t wide_len = needle.size() * 2;
  if (size < wide_len) {
    return false;
  }
  const uint8_t first_char = static_cast<uint8_t>(needle[0]);
  const uint8_t* cur = data + 1;  // Search odd/low byte of first UTF-16BE char.
  const uint8_t* end = data + (size - wide_len + 2);
  while (cur < end) {
    const void* found =
        std::memchr(cur, first_char, static_cast<size_t>(end - cur));
    if (!found) {
      return false;
    }
    const auto* pos = static_cast<const uint8_t*>(found);
    if (pos[-1] == 0x00) {
      const uint8_t* base = pos - 1;
      bool matched = true;
      for (size_t i = 1; i < needle.size(); ++i) {
        if (base[i * 2] != 0x00 ||
            base[i * 2 + 1] != static_cast<uint8_t>(needle[i])) {
          matched = false;
          break;
        }
      }
      if (matched) {
        return true;
      }
    }
    cur = pos + 1;
  }
  return false;
}

inline EngineDetectionResult DetectEngineFromToken(std::string_view token,
                                                   const char* source) {
  if (token.empty()) {
    return {};
  }
  for (const auto& sig : kEngineTokenSignatures) {
    if (ContainsCaseInsensitive(token, sig.token)) {
      return {sig.engine, sig.token, source};
    }
  }
  return {};
}

inline EngineDetectionResult DetectEngineFromBinaryRegion(const uint8_t* data,
                                                          size_t size,
                                                          const char* source) {
  if (!data || size == 0) {
    return {};
  }
  const size_t scan_size =
      size > kMaxEngineScanBytesPerSection ? kMaxEngineScanBytesPerSection : size;
  for (const auto& sig : kEngineBinarySignatures) {
    const std::string_view needle(sig.token);
    if (ContainsAsciiBytes(data, scan_size, needle)) {
      return {sig.engine, sig.token, source};
    }
    if (sig.match_utf16be &&
        ContainsUtf16BeAsciiBytes(data, scan_size, needle)) {
      return {sig.engine, sig.token, source};
    }
  }
  return {};
}

struct BinaryRegionView {
  const uint8_t* data = nullptr;
  size_t size = 0;
  const char* label = "pe";
};

struct EngineProbeInput {
  const std::string_view* tokens = nullptr;
  size_t token_count = 0;
  const char* token_source = "xex_headers";
  const BinaryRegionView* regions = nullptr;
  size_t region_count = 0;
};

inline EngineDetectionResult DetectEngine(const EngineProbeInput& input) {
  for (size_t i = 0; i < input.token_count; ++i) {
    const auto hit = DetectEngineFromToken(input.tokens[i], input.token_source);
    if (hit.detected()) {
      return hit;
    }
  }
  for (size_t i = 0; i < input.region_count; ++i) {
    const auto& region = input.regions[i];
    const auto hit =
        DetectEngineFromBinaryRegion(region.data, region.size, region.label);
    if (hit.detected()) {
      return hit;
    }
  }
  return {};
}

}  // namespace game_quirks
}  // namespace xe

#endif  // XENIA_ENGINE_DETECT_H_
