// SPDX-License-Identifier: WTFPL
#ifndef XENIA_QUIRK_HIERARCHY_LOGIC_H_
#define XENIA_QUIRK_HIERARCHY_LOGIC_H_

#include <cstdint>
#include <string>
#include <unordered_map>

namespace xe {
namespace game_quirks {

// Strict 4-layer configuration precedence hierarchy (lowest -> highest):
//   1. Global / Hardware exact defaults (driver-scoped, e.g. RADV/Xclipse)
//   2. Engine Profile (auto-detected by default via .xex / GAME:\ VFS / PE
//      sections, plus early Title-ID fallback for startup-only cvars)
//   3. Per-Title Exceptions (Title-ID specific compatibility/tuning patches)
//   4. User Preferences (per-game config/<TITLEID>.config.toml overrides)
enum class QuirkLayer : uint8_t {
  kNone = 0,
  kLayer1HostDefault = 1,
  kLayer2Engine = 2,
  kLayer3Title = 3,
  kLayer4UserGameConfig = 4,
};

inline constexpr const char* QuirkLayerName(QuirkLayer layer) {
  switch (layer) {
    case QuirkLayer::kLayer1HostDefault:
      return "Layer 1 host default";
    case QuirkLayer::kLayer2Engine:
      return "Layer 2 engine profile";
    case QuirkLayer::kLayer3Title:
      return "Layer 3 per-title quirk";
    case QuirkLayer::kLayer4UserGameConfig:
      return "Layer 4 user per-game config";
    case QuirkLayer::kNone:
    default:
      return "global default";
  }
}

// Tracks the highest-precedence layer that has claimed each cvar key for the
// active title launch. Guarantees `4 > 3 > 2 > 1` regardless of the order in
// which Apply(), LoadGameConfig(), ApplyDeferredHostQuirks(), and
// ApplyDetectedEngine() execute.
class QuirkLayerPrecedence {
 public:
  void Reset() { owners_.clear(); }

  QuirkLayer OwnerOf(const char* cvar_name) const {
    if (!cvar_name || !cvar_name[0]) {
      return QuirkLayer::kNone;
    }
    auto it = owners_.find(cvar_name);
    return it == owners_.end() ? QuirkLayer::kNone : it->second;
  }

  // Returns true if `candidate` is allowed to write `cvar_name`.
  // - Layer 1 may only write keys untouched by any quirk/user layer AND still
  //   at their default value (`cvar_at_default` must be true).
  // - Layers 2..4 may overwrite any equal-or-lower layer, never a higher layer.
  bool CanApply(const char* cvar_name, QuirkLayer candidate,
                bool cvar_at_default = true) const {
    if (!cvar_name || !cvar_name[0] || candidate == QuirkLayer::kNone) {
      return false;
    }
    const QuirkLayer existing = OwnerOf(cvar_name);
    if (candidate == QuirkLayer::kLayer1HostDefault) {
      return existing == QuirkLayer::kNone && cvar_at_default;
    }
    return static_cast<uint8_t>(candidate) >= static_cast<uint8_t>(existing);
  }

  // Records `layer` as the owner of `cvar_name` if it is at least as high as
  // the current owner.
  void Record(const char* cvar_name, QuirkLayer layer) {
    if (!cvar_name || !cvar_name[0] || layer == QuirkLayer::kNone) {
      return;
    }
    auto& slot = owners_[cvar_name];
    if (static_cast<uint8_t>(layer) >= static_cast<uint8_t>(slot)) {
      slot = layer;
    }
  }

  // Atomically checks CanApply() and records ownership on success.
  bool TryClaim(const char* cvar_name, QuirkLayer candidate,
                bool cvar_at_default = true,
                QuirkLayer* blocked_by = nullptr) {
    if (!CanApply(cvar_name, candidate, cvar_at_default)) {
      if (blocked_by) {
        *blocked_by = OwnerOf(cvar_name);
      }
      return false;
    }
    Record(cvar_name, candidate);
    return true;
  }

 private:
  std::unordered_map<std::string, QuirkLayer> owners_;
};

}  // namespace game_quirks
}  // namespace xe

#endif  // XENIA_QUIRK_HIERARCHY_LOGIC_H_
