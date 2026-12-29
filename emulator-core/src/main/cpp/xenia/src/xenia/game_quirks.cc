// SPDX-License-Identifier: WTFPL
#include "xenia/game_quirks.h"

#include <array>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_set>
#include <variant>

#include "xenia/base/cvar.h"
#include "xenia/base/logging.h"
#include "xenia/base/platform.h"

#if XE_PLATFORM_xendroid || XE_PLATFORM_ANDROID
#include <unistd.h>
DECLARE_string(vulkan_lib_path);
#endif

namespace xe {
namespace game_quirks {

namespace {

bool IsTurnipAdreno750OrNewer() {
#if XE_PLATFORM_xendroid || XE_PLATFORM_ANDROID
  const RecordedVulkanDriverKind kind = GetRecordedVulkanDriverKind();
  if (kind != RecordedVulkanDriverKind::kUnknown &&
      kind != RecordedVulkanDriverKind::kMesaTurnip) {
    return false;
  }
  if (kind == RecordedVulkanDriverKind::kUnknown &&
      (cvars::vulkan_lib_path.empty() || access("/dev/kgsl-3d0", F_OK) != 0)) {
    return false;
  }
  const char* source = "none";
  const int model = DetectAndroidAdrenoModel(&source);
  const bool result = IsAdreno750OrNewerModel(model);
  XELOGI("game_quirks: Adreno model={} (source={}) -> adreno750_or_newer={}",
         model, source, result);
  return result;
#else
  return false;
#endif
}

bool IsMesaRadvDriver() {
  return GetRecordedVulkanDriverKind() == RecordedVulkanDriverKind::kMesaRadv;
}

// Guard D9: clean Vulkan driver classification via
// VkPhysicalDeviceDriverProperties::driverID (never probing device nodes so
// Mesa PanVK never triggers proprietary Mali quirks).
bool IsArmMaliProprietaryDriver() {
  return GetRecordedVulkanDriverKind() ==
         RecordedVulkanDriverKind::kArmProprietary;
}

// Guard D9: Qualcomm proprietary driver only (zero impact on Mesa Turnip).
bool IsQualcommProprietaryDriver() {
  return GetRecordedVulkanDriverKind() ==
         RecordedVulkanDriverKind::kQualcommProprietary;
}

// Adreno 6xx and older (Snapdragon 865 and below): prefers Vulkan device
// properties recorded at VulkanDevice init (Android 15/16 SELinux-safe) with
// fallback to DetectAndroidAdrenoModel().
bool IsAdrenoBelow700() {
  int model = GetRecordedVulkanAdrenoModel();
#if XE_PLATFORM_xendroid || XE_PLATFORM_ANDROID
  if (model == 0) {
    model = DetectAndroidAdrenoModel();
  }
#endif
  return IsAdrenoBelow700Model(model);
}

std::mutex& QuirkStateMutex() {
  static std::mutex mutex;
  return mutex;
}
uint32_t g_active_quirk_title_id = 0;
GameEngine g_detected_engine = GameEngine::kUnknown;
QuirkLayerPrecedence& LayerPrecedence() {
  static QuirkLayerPrecedence precedence;
  return precedence;
}
std::unordered_set<uint8_t>& AppliedEngineProfiles() {
  static std::unordered_set<uint8_t> applied;
  return applied;
}

}  // namespace

using QuirkValue = std::variant<bool, int64_t, double, const char*>;

struct Quirk {
  uint32_t title_id;
  const char* cvar;
  QuirkValue value;
  const char* note;
  // Only on hosts where this returns true; every host when null.
  bool (*host_condition)() = nullptr;
};

// Entries apply at per-game-config priority, so a user's own per-game config
// still overrides them.
static const Quirk kQuirks[] = {
    // Ninja Gaiden 2: the opening FMV renders as three time-skewed vertical
    // slices when the restore half of the saverest inline is active. Every
    // emitted expansion verifies correct, so the current reading is a latent
    // guest-side race between the slice decode workers that the faster
    // epilogues expose. Keep the save half inlined, call the restores.
    {0x544307D5, "inline_gprlr_saverest_parts", int64_t(1),
     "FMV slice desync with inlined restores"},
    {0x4D5307D1, "spirv_multiply_zero_test_on_bits", true,
     "ir3 cannot compile fmadz"},
    {0x494707D4, "vulkan_in_pass_resolve", true, "in-pass resolves tuned here"},
    {0x49470804, "vulkan_in_pass_resolve", true, "in-pass resolves tuned here"},
    // Red Dead Redemption: in-pass color resolves eliminate blocking stalls
    // (0.5 -> 0.0) and reduce GPU frame time (28.5-29.7 -> 26.5 ms) with clean
    // rendering on Adreno 825 / Turnip (Wave 5 factorial A/B, 2026-11-25).
    {0x5454082B, "vulkan_in_pass_resolve", true,
     "in-pass resolves reduce GPU time and blocking stalls"},
    {0x494707D4, "network_enabled", false, "hangs on a blocking recvfrom"},
    {0x49470804, "network_enabled", false, "hangs on a blocking recvfrom"},
    {0x4E4D083A, "spirv_multiply_zero_test_on_bits", true,
     "ir3 cannot compile fmadz"},
    // NFS Most Wanted (Criterion): the Turnip compiler rejects fmadz in VS
    // 13EE4011483DC17D. The bit test preserves the SM3 zero-multiply result.
    {0x45410961, "spirv_multiply_zero_test_on_bits", true,
     "ir3 cannot compile fmadz in the first 3D scene"},
    // Its CPU consumes memory-exported geometry. Without guest-visible
    // exports the CPU/GPU handshake stalls at PM4_WAIT_REG_MEM after the FMV.
    {0x45410961, "memexport_enable", true,
     "CPU consumes memexport output before continuing the command stream"},
    {0x45410961, "readback_resolve", "uma",
     "host-mapped fallback for memexport when guest RAM import is unavailable"},
    // It moves depth surfaces between 4x and 1x MSAA like Forza Horizon's
    // shadow atlas (1040x2528 at 13 tiles of pitch, among others): ~105
    // transfers and ~13400 tiles a frame. Into the 1x surfaces of their
    // samples, ~6000 tiles: +7% fps cool (11.5 -> 12.3, GPU 67.9 -> 64.8 ms a
    // frame, two pairs of arms switched in one session) and +8% hot, the same
    // image on Connors Bridge Road (2026-10-07).
    {0x45410961, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x45410961, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // It samples its reflection cube map between the 36 resolves building its
    // faces and mips every frame, and each reloaded the whole cube: GPU busy
    // 43.5 -> 41.1 ms a frame at the first race's start line, the same image
    // (2026-10-08).
    {0x45410961, "texture_partial_reload", true,
     "only the layers and levels written since the last load reloaded"},
    // Its command stream waits on memory once a frame (~7 ms) for its CPU to
    // finish with the exported data. Re-checked within 200 us instead of
    // after the 1 ms poll interval, the write is seen 0.69 -> 0.29 ms later
    // on average, the wait 7.76 -> 7.23 ms (2026-10-08).
    {0x45410961, "wait_reg_mem_backoff", true,
     "unmet memory waits re-checked early"},
    {0x45410961, "wait_reg_mem_backoff_max_us", int64_t(200),
     "unmet memory waits re-checked within 200 us"},
    // Forza Horizon: exact (the same image for every input); on the POCO F7
    // (Adreno 825), with the cheaper 21-bit rounding that went with the Xenos
    // scalar ops, +3.0% fps, -3.7% GPU time (AB5, 2026-09-29).
    {0x4D5309C9, "spirv_texture_sign_branch", true,
     "exact texture sign decode in a uniform branch"},
    // Exact too: ~10 full-screen textures reloaded per frame skip the copy from
    // a buffer; +4.5% fps, -5.4% GPU time on the POCO F7 (2026-09-29).
    {0x4D5309C9, "vulkan_texture_load_to_image", true,
     "texture loads straight into the image"},
    // Exact: the resolves store into the textures read back from them, whose
    // uploads are then skipped (3.0 -> 0.75 ms per frame, GPU -1.4 ms, +1.4%
    // fps with the POCO F7 cool; 2026-09-30).
    {0x4D5309C9, "vulkan_direct_host_resolve_to_texture", true,
     "resolves store straight into their textures"},
    // #65: spirv_ps_relaxed_math and host_alpha_to_coverage removed for Forza
    // Horizon (0x4D5309C9) because they caused ground/under-car flicker on
    // Adreno 740/750.
    // The shadow atlas is cleared by 4x depth-only quads read back as 1x: no
    // more 1x <-> 4x transfers of it, GPU time -1.1 ms (-3.4%), the same
    // shadows (depth at the double-resolution pixel centers instead of the 4x
    // sample positions; 2026-09-30).
    {0x4D5309C9, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    // The Direct3D wait for the GPU (only the code with this signature - its
    // first 16 instructions - so another build is left alone) sleeps until
    // the command processor makes progress instead of spinning: Guest CPU 0
    // 97% -> 37% of a core, the same fps (AB3, AB5).
    {0x4D5309C9, "spin_park_guest_functions", "829F04A8:B864F65007F969C0",
     "the Direct3D GPU wait parks instead of spinning"},
    {0x4D5309C9, "spin_park_mode", int64_t(1),
     "the Direct3D GPU wait parks instead of spinning"},
    // Forza Horizon never reads the 7e3 alpha: +3.1% fps, -3.5% GPU time
    // (AB3), the same image in motion (AB5).
    {0x4D5309C9, "render_target_7e3_as_r11g11b10", true,
     "7e3 scene color in 32 bpp"},
    // The clear of a resolve inside the game's own render pass: with the
    // draw barriers moved to the resolve, render passes 205 -> ~133 per frame
    // (AB8), the same GPU time at the 30 fps cap (S18, 2026-10-01). Every
    // visual check since AB7 ran with it.
    {0x4D5309C9, "vulkan_resolve_clear_in_guest_pass", true,
     "resolve clears inside the game's render pass"},
    // Turnip's early preamble costs every draw ~1.6 us of GPU time when the
    // draws are small (one-primitive main pass draws 2.8 -> 1.2 us, S20); off,
    // GPU time -0.8 ms (-2.4%) per frame at the 30 fps cap (S21, 2026-10-01).
    // Only Turnip reads it; the pipeline cache file is separate per flags.
    {0x4D5309C9, "ir3_debug", "noearlypreamble",
     "no early shader preamble in the Turnip compiler"},
    // The EDRAM is reused by targets that start with a clear quad: the
    // transfers it overwrites are skipped - 11 of 49 transfers and 3.7 of 12.5
    // thousand tiles per frame, GPU time -1.1 ms (-3.1%) at the 30 fps cap,
    // the same image parked and over a drive (S24, 2026-10-01).
    {0x4D5309C9, "skip_overwritten_transfers", true,
     "no transfers into what the draw overwrites"},
    // The 1280x720 lighting marks stencil at 640x360 4x (quads with texture-
    // less pixel shaders) between 1x passes: drawn into the 1x surface of
    // their samples, transfers 8071 -> 3703 tiles a frame, GPU time -1.7 ms
    // (-5.2%) at the 30 fps cap, the same image parked (S28, 2026-10-01).
    {0x4D5309C9, "vulkan_samples_as_pixels_simple_ps", true,
     "4x stencil marking with simple pixel shaders into the 1x surface"},
    // Transfers a clear quad covers in part (whole rows of tiles claimed, less
    // drawn) copy only the rest: 9 a frame, GPU time -0.1 to -0.2 ms at the
    // 30 fps cap, the same image parked (S37, 2026-10-01).
    {0x4D5309C9, "skip_overwritten_transfers_cutout", true,
     "transfers skip the part the draw overwrites"},
    // Exact: the texture signs (mostly gamma) as specialization constants of
    // the pixel shader pipelines, no runtime branches around the samples - GPU
    // time -1.9 ms (-7.9%) at the 30 fps cap, both restart A/B pairs within
    // 0.1 ms, the same image parked (S40, 2026-10-01). The first launch after
    // the change compiles the pixel shader pipelines again.
    {0x4D5309C9, "spirv_texture_sign_specialization", true,
     "texture signs known to the host compiler per pipeline"},
    // 2D fetches with the LOD the host computes (implicit LOD plus the bias)
    // instead of 4 coarse derivatives and an explicit-gradient sample: with
    // the signs specialized the texture pipe limits - GPU time -1.6 ms (-7%)
    // at the 30 fps cap, both restart A/B pairs within 0.2 ms, the same image
    // parked (S43, 2026-10-01). Neutral in AB10, when branches still wrapped
    // the samples.
    {0x4D5309C9, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    // Vertex shaders without the Shader Model 3 "0 * x = 0" emulation (a
    // third of the main pass vertex shaders' instructions): the same positions
    // for finite operands, so the passes still match - GPU time -0.7 ms at the
    // 30 fps cap (S43, S45: both restart A/B pairs), no depth fighting on the
    // road markings over a drive (S45, 2026-10-01).
    {0x4D5309C9, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    // Re-enabled after e2e69a3c4 fixed later-band intra-band replays
    // (TilingBandDrawSet::first_band) and 64-bit SET_BIN_SELECT notification
    // (#65): POCO F7 hardware Gate V4 ABBA measured draws -34.3%,
    // GPU -2.70 ms / -13.4%, FPS +7.2%, entry_ssim=1.00000, with boot-time
    // merge_tiling_bands=true keeping the barn and autumn trees 100% intact at
    // 2.6 MI / 119 mph.
    {0x4D5309C9, "merge_tiling_bands", true,
     "the bands of predicated tiling drawn as one"},
    // The JIT with the host's NaN rules for scalar FPU and VMX arithmetic
    // (like the x64 backend: only which NaN an operation with a NaN input
    // returns differs) and leaves up to 32 instructions inlined; loads and
    // stores stay bit exact (lfs/stfs keep signaling NaNs, so data copied
    // through float registers is untouched). With the exact paths cheap
    // (2026-10-02) the gain is small: Guest CPU 5 56.0-56.4 M instructions
    // per frame against 52.7-63.5 without, Guest CPU 1 -2%, at the 30 fps
    // cap (S67, b85); the same image parked.
    {0x4D5309C9, "a64_fpu_nan_fixup", false,
     "scalar FPU NaNs by the host's rules"},
    {0x4D5309C9, "a64_vmx_nan_fixup", false, "VMX NaNs by the host's rules"},
    {0x4D5309C9, "inline_leaf_max_instructions", int64_t(32),
     "leaves up to 32 instructions inlined"},
    // Adreno 6xx and older (dfdx047/Xenolith 116c6a1e4): 4x render targets
    // stored with 2 samples (+26% FPS on Adreno 650).
    {0x4D5309C9, "msaa_4x_as_2x", true,
     "4x MSAA stored as 2x on Adreno 6xx and older", IsAdrenoBelow700},
    // Arm Mali proprietary driver only (dfdx047/Xenolith 3a872c930, Guard D9:
    // VK_DRIVER_ID_ARM_PROPRIETARY, never PanVK): native HW 4x MSAA avoids
    // 2560x1024 4x fragment cost (+23.8% FPS on Mali-G615).
    {0x4D5309C9, "vulkan_msaa_4x_as_2x2", false,
     "native hardware 4x MSAA avoids 2560x1024 4x fragment cost on Mali",
     IsArmMaliProprietaryDriver},
    // Forza Horizon 2 (the same engine family) takes Forza Horizon's GPU
    // quirks: racing in its first race at full throttle, GPU time 41.1 / 36.4
    // -> 20.2 / 20.2 ms per frame, 24-27 -> 29.95 fps, frames over 37 ms
    // 38-79% -> 0.7% (S70, b89, 2026-10-02); the exact ones alone 29.0 / 26.8
    // ms. The same image at the same spots of the race, no seams at the band
    // boundaries. Without the spin park (Forza Horizon's address). Its band
    // merge relies on merge_tiling_bands_call_sites: 100-200 draws a frame
    // were otherwise taken for an earlier band's (whole blocks of Castelletto
    // missing until close). With the rest of Forza Horizon's quirks too (the
    // 7e3 render target as R11G11B10, the host's NaN rules), against the
    // defaults alone: GPU time 9.37 -> 7.98 ms per frame driving, the same
    // streets (2026-10-05).
    {0x4D530AA4, "spirv_texture_sign_specialization", true,
     "texture signs known to the host compiler per pipeline"},
    {0x4D530AA4, "spirv_texture_sign_branch", true,
     "exact texture sign decode in a uniform branch"},
    {0x4D530AA4, "skip_overwritten_transfers", true,
     "no transfers into what the draw overwrites"},
    {0x4D530AA4, "skip_overwritten_transfers_cutout", true,
     "transfers skip the part the draw overwrites"},
    {0x4D530AA4, "vulkan_texture_load_to_image", true,
     "texture loads straight into the image"},
    {0x4D530AA4, "vulkan_direct_host_resolve_to_texture", true,
     "resolves store straight into their textures"},
    {0x4D530AA4, "vulkan_resolve_clear_in_guest_pass", true,
     "resolve clears inside the game's render pass"},
    {0x4D530AA4, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x4D530AA4, "spirv_ps_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in pixel shaders"},
    {0x4D530AA4, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x4D530AA4, "host_alpha_to_coverage", true,
     "alpha to coverage by the host's fixed function"},
    {0x4D530AA4, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x4D530AA4, "vulkan_samples_as_pixels_simple_ps", true,
     "4x stencil marking with simple pixel shaders into the 1x surface"},
    {0x4D530AA4, "merge_tiling_bands", true,
     "the bands of predicated tiling drawn as one"},
    {0x4D530AA4, "ir3_debug", "noearlypreamble",
     "no early shader preamble in the Turnip compiler"},
    {0x4D530AA4, "render_target_7e3_as_r11g11b10", true,
     "7e3 scene color in 32 bpp"},
    {0x4D530AA4, "a64_fpu_nan_fixup", false,
     "scalar FPU NaNs by the host's rules"},
    {0x4D530AA4, "a64_vmx_nan_fixup", false,
     "VMX NaNs by the host's rules"},
    // Arm Mali proprietary driver only (dfdx047/Xenolith 3a872c930, Guard D9).
    {0x4D530AA4, "vulkan_msaa_4x_as_2x2", false,
     "native hardware 4x MSAA avoids 2x2 fragment cost on Mali",
     IsArmMaliProprietaryDriver},
    // Need for Speed: Most Wanted (2005, 454107D9): on Mesa RADV / Xclipse
    // (IMR RDNA2), VK_EXT_multisampled_render_to_single_sampled is software-
    // emulated per render pass (+127 ms CPU replay / +51 ms GPU on 47+
    // 1280x256 passes). Single-sample MSAA storage preserves full DCC with
    // zero per-pass MSAA resolve overhead; depth texture-only avoids writing
    // 1600x1600 shadow depth resolves to guest RAM while keeping UMA readbacks
    // enabled for the small CPU-read buffers (~7-9 KB/frame).
    {0x454107D9, "vulkan_msaa_single_sample_storage", true,
     "single-sample storage for 4x MSAA targets with full DCC on Xclipse",
     IsMesaRadvDriver},
    {0x454107D9, "vulkan_direct_host_resolve_texture_only", true,
     "1600x1600 shadow depth resolves stay in promoted textures on Xclipse",
     IsMesaRadvDriver},
    {0x454107D9, "alu_round_toward_zero", false,
     "vertex math with the host's rounding", IsMesaRadvDriver},
    {0x454107D9, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders", IsMesaRadvDriver},
    {0x454107D9, "spirv_ps_relaxed_math", int64_t(9),
     "relaxed math + FMA in pixel shaders", IsMesaRadvDriver},
    {0x454107D9, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD", IsMesaRadvDriver},
    {0x454107D9, "spirv_ps_relaxed_precision", int64_t(2),
     "selective FP16 RelaxedPrecision for pure color/lighting PS math",
     IsMesaRadvDriver},
    // Early-2005 XDK Direct3D GPU wait step (825A5D18, no db16cyc sled, first
    // 16 PPC instructions signed by XXH3): hooked at function entry by
    // A64Emitter::Emit to park on WaitGuestGpuProgress instead of spinning.
    // Galaxy A55 live A/B (2026-12-13): Guest CPU 2 74.8% -> 21.0% (-71.9%),
    // cpu-cycles:u -70.5%, instructions:u -91.3%, L1d loads -93.9%, locked
    // 60.00 FPS (min 60.00, 16.67 ms).
    {0x454107D9, "spin_park_guest_functions", "825A5D18:0DC1A595665D1133",
     "the Direct3D GPU wait parks instead of spinning"},
    {0x454107D9, "spin_park_mode", int64_t(1),
     "the Direct3D GPU wait parks instead of spinning"},
    // Gears of War 1 (4D5307D5, Unreal Engine 3):
    // Core UE3 defaults live in Layer 2 kUnrealEngine3Quirks [ENG-UE3] below.
    // Layer 3 keeps title-verified aggressive UE3 overrides on Exynos 1480 /
    // Xclipse 530 RADV (2026-12-12): 107 HW occlusion queries, 20 unused UMA
    // readbacks, 7e3->R11G11B10, 2x MSAA single-sample storage, texture-only
    // resolves, relaxed PS math=9, and D3D9 GPU wait spin-park. Never enable
    // vulkan_resolve_compute_64x1, vulkan_in_pass_resolve, merge_tiling_bands,
    // or wave32 on Xclipse 530.
    {0x4D5307D5, "spirv_ps_relaxed_math", int64_t(9),
     "relaxed math + FMA in pixel shaders"},
    {0x4D5307D5, "occlusion_query", "fake",
     "skip 107 HW occlusion queries + CopyQueryPoolResults per frame"},
    {0x4D5307D5, "readback_resolve", "none",
     "skip unused UMA resolve readbacks per frame"},
    {0x4D5307D5, "render_target_7e3_as_r11g11b10", true,
     "32 bpp B10G11R11 for 7e3 HDR scene color on Xclipse",
     IsMesaRadvDriver},
    {0x4D5307D5, "vulkan_msaa_single_sample_storage", true,
     "single-sample storage for 2x MSAA targets with full DCC on Xclipse",
     IsMesaRadvDriver},
    {0x4D5307D5, "vulkan_direct_host_resolve_texture_only", true,
     "depth resolves stay in promoted textures instead of a guest RAM copy "
     "(readback_resolve is none for this title)",
     IsMesaRadvDriver},
    {0x4D5307D5, "vulkan_direct_host_resolve_color_texture_only", true,
     "color resolves stay in promoted textures without guest RAM copy "
     "(readback_resolve is none; A/B -1.43 ms/fr resolve, identical)",
     IsMesaRadvDriver},
    // Direct3D GPU wait step (8222F460, first 16 PPC instructions signed by
    // XXH3): collapsed to OPCODE_SPIN_BACKOFF by DelayCountdownCollapsePass
    // once branch ContextBarriers are omitted. Parks on WaitGuestGpuProgress
    // instead of busy-spinning: Galaxy A55 live A/B (Act 1 cell, 2026-12-13)
    // Guest CPU 3 75.5% -> 35.2% (-53.4%), cpu-cycles:u -34.6%, instructions:u
    // -50.1%, L1d loads -55.1%, locked 30.00 FPS.
    {0x4D5307D5, "spin_park_guest_functions", "8222F460:997C9AAB10870430",
     "the Direct3D GPU wait parks instead of spinning"},
    {0x4D5307D5, "spin_park_mode", int64_t(1),
     "the Direct3D GPU wait parks instead of spinning"},
    // The Sims 3 (EAGL/Sims3): on Xclipse 530 live A/B in house, yard, and
    // zoomed-out neighborhood verified these settings pixel-identical:
    // - Direct host depth/color texture-only resolves: 1024x1024 depth
    //   1.22 -> 0.83 ms/fr (-32%), total resolves 9.13 -> 6.18 ms/fr (-32%),
    //   with save/CAS/HUD portraits intact.
    // - vulkan_msaa_single_sample_storage + FP16 PS + 2x1 VRS: 640x720 2x pass
    //   12.99 -> 10.94 ms (-16% @ 750 MHz), 640x720 depth resolve
    //   1.43 -> 0.85 ms (-41%), house locked 30.0 FPS @ 73% GPU (61-65C),
    //   neighborhood GPU cruises at 648-750 MHz (54-56C).
    // - shm_unwatch_decay_frames=8: prevents double/triple-buffered dynamic
    //   buffers from decaying back to watched every frame (protects 219 -> 134,
    //   faults 184 -> 116/fr).
    // - Explicitly keep spirv_ps_relaxed_math=0: =9 turns bathroom sinks and
    //   porch highlights bright blue in EA EAGL pixel shaders. Never enable
    //   submit_on_primary_buffer_end=false (reopens 10.8 -> 31.2/fr),
    //   vulkan_in_pass_resolve, merge_tiling_bands, or wave32 here.
    {0x454108E2, "vulkan_direct_host_resolve_texture_only", true,
     "depth resolves stay in promoted textures on Xclipse (1.22 -> 0.83 "
     "ms/fr)",
     IsMesaRadvDriver},
    {0x454108E2, "vulkan_direct_host_resolve_color_texture_only", true,
     "color resolves stay in promoted textures on Xclipse (-2.5 to -3.0 "
     "ms/fr)",
     IsMesaRadvDriver},
    {0x454108E2, "vulkan_shading_rate", int64_t(1),
     "2x1 hardware VRS on multisampled 3D scene passes on Xclipse",
     IsMesaRadvDriver},
    {0x454108E2, "vulkan_msaa_single_sample_storage", true,
     "single-sample storage for 2x MSAA targets on Xclipse (-16% 640x720 "
     "pass, -41% 640x720 depth resolve)",
     IsMesaRadvDriver},
    {0x454108E2, "spirv_ps_relaxed_precision", int64_t(2),
     "selective FP16 RelaxedPrecision for PS color/lighting on Xclipse",
     IsMesaRadvDriver},
    {0x454108E2, "spirv_ps_relaxed_math", int64_t(0),
     "preserve exact SM3 PS math (relaxed_math=9 turns EAGL porcelain/porch "
     "highlights bright blue)"},
    {0x454108E2, "alu_round_toward_zero", false,
     "vertex math with host rounding"},
    {0x454108E2, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x454108E2, "spirv_texture_implicit_lod", true,
     "2D texture fetches with host LOD"},
    {0x454108E2, "shm_unwatch_decay_frames", int64_t(8),
     "keep multi-buffered dynamic vertex/constant rings unwatched across "
     "frames (faults 184 -> 116/fr, protects 219 -> 134/fr)"},
    // Gears of War 3 (Unreal Engine 3) draws the depth of each projected
    // shadow at 4x MSAA into EDRAM it then reads as 1x - 20 shadows a frame in
    // its first checkpoint, each a 4x -> 1x and a 1x -> 4x transfer: 96
    // transfers (36700 tiles) and 143 render passes a frame, GPU-bound at 25
    // fps. Into the 1x surfaces of their samples (with the overwritten
    // transfers skipped, on for every title), 6300 tiles and 66 render passes
    // a frame, 30 fps (its cap), the same shadows (fork.opt b105, runtime
    // switches in the same scene, 2026-10-05).
    {0x4D5308AB, "vulkan_depth_4x_as_1x", true,
     "4x depth-only shadow draws into the 1x surface of their samples"},
    {0x4D5308AB, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // Software round-toward-zero in vertex shaders (after 2026-10-05) pushed
    // that same fountain checkpoint (~2520 draws, 65 passes, 6298 tiles a
    // frame) back to 21.3-21.6 fps, 44.6-45.2 ms of GPU a frame with pass
    // timestamps (1280x2048 scene pass 29.2-29.9 ms, 1120x2352 shadow pass
    // 3.3-3.4 ms). Measured on the POCO F7 (Adreno 825, Turnip V38,
    // 2026-11-18):
    // - Without software RTZ: 31.3 ms (1280x2048 18.8 ms, 1120x2352 1.33 ms),
    //   no exploding or z-fighting geometry in the scene.
    // - Without SM3 zero-multiply emulation in vertex shaders (exact for finite
    //   operands, so positions still match across passes): 40.8 ms (1280x2048
    //   25.5 ms).
    // - 2D fetches with the host's implicit LOD: 43.5 ms.
    // - Texture loads straight into the image (exact, interleaved A/B):
    //   45.2 -> 44.5 ms (misc 5.58 -> 4.65 ms).
    // Together: 28.2 ms of GPU a frame (-37%, 1280x2048 15.3 ms, 1120x2352
    // 1.01 ms), 29.3-30 fps even with pass timestamps on, the same sky,
    // horizon, cobblestone ground and fountain. Memexport barriers by range,
    // structured forward jumps and coarse 4x-as-1x were neutral here.
    {0x4D5308AB, "alu_round_toward_zero", false,
     "vertex math with the host's rounding"},
    {0x4D5308AB, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x4D5308AB, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x4D5308AB, "vulkan_texture_load_to_image", true,
     "texture loads straight into the image"},
    // Crysis 3 (CryENGINE 3) moves one 1350-tile depth surface between 1x and
    // 4x MSAA 47 times each way a frame on the deck of its first checkpoint:
    // 156 transfers (45100 tiles) and 211 render passes a frame, GPU-bound at
    // ~22 fps (39.6 ms of GPU a frame). Into the 1x surfaces of their samples,
    // 46 transfers (8400 tiles) and 109 render passes: GPU time -15%, +10%
    // fps over all arms, -17% and +18% against the neighboring ones, the same
    // image standing in the rain (fork.ui, runtime switches interleaved in one
    // session, 2026-10-06). The depth draws alone save only 1.1 ms.
    {0x4541098E, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x4541098E, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // Its lighting and HDR copies go through integers: the light buffers (7e3
    // in the EDRAM) are resolved as k_2_10_10_10 with exponent bias +10, the
    // scene and the bloom 7e3 to k_10_11_11 (+6) and k_16_16_16_16 (+11), all
    // to unsigned integer destinations, and sampled with the integer
    // num_format and the opposite exponent adjustment (-7, -6, -11) - a
    // lossless HDR round trip. Packed as unsigned fractions, the copies
    // saturated (the light buffers 100% white, the scene ~98%, the exposure
    // chain 0) and the lit surfaces went black; with only the fetch side
    // honoured, the screen went white. Both sides: the lighting of the
    // original, with the direct resolves and the resolves into textures still
    // used for them (frame dump and runtime A/B, 2026-10-06).
    {0x4541098E, "accurate_resolve_number_formats", true,
     "resolve shaders that pack integer destinations"},
    {0x4541098E, "resolve_copy_dest_number_packing", true,
     "resolves honour their integer destinations"},
    {0x4541098E, "texture_integer_num_format", true,
     "integer texture fetches return integers"},
    // Half of the textures it draws on the deck (114-128 of ~260 in frame
    // dumps) were placed by the GPU, in pages its loading screen had resolved
    // to: valid only in the GPU's copy, the guest memory still holding the
    // loading screen (its hint text included). Its streaming writes into the
    // same pool - guest stores and file reads straight into it - invalidated
    // whole pages, and their reupload from guest memory put that in place of
    // the neighbouring textures: in one of four launches Psycho was drawn
    // blue. The GPU's data in those pages is kept now; the image and GPU time
    // as before (24.8 ms a frame, 2026-10-07).
    {0x4541098E, "shared_memory_preserve_gpu_writes", true,
     "CPU writes keep the GPU's data in their pages"},
    // Its worker threads spin on NtYieldExecution whenever they have no job:
    // the 6 guest CPU threads took 460-490% of a core standing still at the
    // 30 fps cap, the phone ~10.7 W, and the SoC throttles within minutes (big
    // cores capped from 2.8-3.2 to ~2.07 GHz, the GPU 4 steps down). Sleeping
    // 50 us per empty yield once a spin is under way: 255-296%, the same 30
    // fps and GPU time (runtime switch interleaved in one session; 20 us:
    // 9.8 W against 10.7 W unplugged, 2026-10-06).
    {0x4541098E, "guest_yield_sleep_us", int64_t(50),
     "spinning workers give the host core back"},
    // Exact: it copies the scene into one k_10_11_11 texture 7.5-9.5 times a
    // frame and samples it after each copy, reloading the whole 1152x720 every
    // time; with the resolves storing into it (and into its other resolve
    // destinations), reloads 1.8-2.4 -> 0.02-0.08 ms, GPU time 28.5 -> 26.9
    // ms a frame, the same image (runtime switch interleaved in one session,
    // 2026-10-06).
    {0x4541098E, "vulkan_direct_host_resolve_to_texture", true,
     "resolves store straight into their textures"},
    // 2D fetches with the LOD the host computes instead of 4 coarse
    // derivatives and an explicit-gradient sample: main pass 12.8 -> 11.0 ms,
    // the 640x4096 passes 2.0 -> 1.5 ms, GPU time ~26.4 -> 24.4 ms a frame,
    // the same image standing on the deck (one restart A/B pair at the same
    // temperature, 2026-10-06).
    {0x4541098E, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    // Without the Shader Model 3 "0 * x = 0" emulation and the 21-bit
    // rounding (gone for every title since 2026-10-30) in pixel shaders, and
    // the former in vertex shaders, as for Forza Horizon (measured with 3):
    // main pass 11.4 -> 9.9 ms, the 640x4096 passes 1.57 ->
    // 1.32 ms, GPU time 24.8 -> 23.5 ms a frame with the phone hotter. The
    // same image standing on the deck at night in the rain with the lighting
    // right - no black or white pixels; the colored specks flickering on the
    // pistol's emblem are there with either (restart A/B pair, 2026-10-07).
    {0x4541098E, "spirv_ps_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in pixel shaders"},
    {0x4541098E, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    // It copies memory with the GPU while loading - one vertex shader
    // (D6A6A2ABFA7AF8A1) fetching 32 bytes a vertex and exporting them, about
    // 2000-2500 draws - and its CPU builds index buffers from the copies.
    // Without the export output in guest memory it read what was there
    // before, and the indices of a breakable object's mesh came out off by
    // 435-3036 vertices: read from the tangent data after its positions, its
    // triangles drew blades across the screen when shots hit inside the ship
    // (5 of 6 sessions). Read back right after each exporting draw, no blades
    // in 2 of 2 sessions, but 4.1-5.6% of the frames over 50 ms (1.7-2.1%
    // without); read back as their submissions complete, no blades and 1.4%
    // (frame dumps: the mesh's indices 0-776, positions within 2.03,
    // 2026-10-07).
    {0x4541098E, "memexport_enable", true,
     "its CPU reads what the GPU copies with memory export"},
    {0x4541098E, "memexport_await_fences", true,
     "the copies are in guest memory when the GPU signals"},
    {0x4541098E, "memexport_readback_deferred", true,
     "the copies read back as submissions complete, not per draw"},
    {0x4541098E, "readback_resolve", "uma",
     "host-mapped buffer the copies are read back from"},
    // Presented with the mailbox mode, after minutes of play SurfaceFlinger
    // took its frames at ever longer intervals (216 -> 400 ms), then none for
    // 112 s while it kept presenting ~31 a second: the image froze until the
    // swapchain was recreated (turning frame generation on, which presents
    // with FIFO). With FIFO, no such stall in ~33 minutes and the same frame
    // times (POCO F7, HyperOS, 2026-10-07).
    {0x4541098E, "vulkan_allow_present_mode_mailbox", false,
     "presentation stalls with the mailbox mode after minutes"},
    // Rise of the Tomb Raider resolves its HDR scene (k_16_16_16_16 in the
    // EDRAM) to a signed k_16_16_16_16 with exponent bias -5 and samples it
    // signed with exponent adjustment +5: packed as an unsigned fraction, the
    // menu's room was missing, a flat blue screen. Its half-resolution
    // ambient occlusion reads texel offsets (0...255) from a k_8_8 texture
    // with the integer num_format. It draws its color grading volume
    // (32x32x32) slice by slice with full-screen rectangles at a normalized Z
    // of -9 (no depth test or writes, clipping on), which the Xenos draws and
    // the host clipped away: the 32 resolves copied what the EDRAM held and
    // the screen came out in green and purple. All three: the menu's lamp-lit
    // room (frame dumps and runtime A/B, POCO F7, 2026-10-13).
    {0x53510823, "accurate_resolve_number_formats", true,
     "resolve shaders that pack signed destinations"},
    {0x53510823, "resolve_copy_dest_number_packing", true,
     "resolves honour their signed destinations"},
    {0x53510823, "texture_integer_num_format", true,
     "integer texture fetches return integers"},
    {0x53510823, "vulkan_depth_clamp_without_depth", true,
     "draws without depth outside the depth range are drawn"},
    // In its first level, without the memory export output in guest memory,
    // saturated cyan patches covered the snow and the rocks of the trail and
    // the ice had magenta specks; with it, none in 4 screenshots over 1.5
    // minutes at the level's start (restart A/B, POCO F7, 2026-10-14; the
    // overlay showed 19-21 FPS with it, 23 without).
    {0x53510823, "memexport_enable", true,
     "its CPU reads what the GPU writes with memory export"},
    {0x53510823, "memexport_await_fences", true,
     "the output is in guest memory when the GPU signals"},
    // Forza Motorsport 4 resolves its car shadow's 16-bit fixed depth moments
    // as signed integers with an exponent bias of +10 and samples them as
    // integers times 2^-15 (num_format integer, exponent adjust -15). Packed
    // as unsigned fractions they saturated, and sampled normalized they came
    // out 2^15 times too small: everything under the car was in shadow, a
    // black square. With both, a race start shows the car's own shadow and no
    // square; with the integer fetch switched off at run time the square is
    // back (runtime A/B, POCO F7, 2026-10-30, without the accurate resolve
    // options).
    {0x4D530910, "resolve_fixed16_bias_copies_integers", true,
     "the car shadow's depth moments resolve as integers"},
    {0x4D530910, "texture_integer_num_format", true,
     "the car shadow samples its depth moments as integers"},
    // Halo: Reach, standing in the first mission: 17 fps with none of these, its
    // limit of 30 fps with them, the sky, the fog and the distant valley matching
    // (2026-11-04). The steps below are measured with the GPU's timestamps, which
    // cost a little: 64.4 ms a frame to start with, 35.9 ms with all of them.
    // Its particles are updated in place by a vertex shader (838B50F94967ACAD)
    // with memory export, 115 draws of 16 particles each, the others also
    // exporting or waiting for that:
    // - Each exporting draw got a barrier, whatever the next draw touched, ending
    //   the render pass and invalidating the GPU's caches: 53.0 ms, 103 render
    //   passes instead of 227, by range.
    // - Each jump of that shader went through a loop and a switch over all its
    //   labels, up to 43 jumps in 14 iterations: 50.5 ms as if and else.
    // - Everything that reaches a memory export, there most of it, was rounded
    //   toward zero in software, which the host can't do in hardware (39184
    //   instructions, 8.6 ms for those draws, down to 4.9 ms). No exploding or
    //   z-fighting geometry on foot in the first mission without it: 43.1 ms.
    // Its half-resolution soft particles (11 draws) kept its depth moving between
    // 1x and 4x, 24000 tiles a frame, down to 13000 with them in the 1x surface,
    // shaded once per 2x2 pixels (2.9 ms). The rest are the exact or tested options
    // of the other titles. NOT spirv_ps_relaxed_math: it darkens the sky and
    // brightens the valley.
    {0x4D53085B, "vulkan_memexport_barriers_by_range", true,
     "barriers only between exports and draws that touch them"},
    {0x4D53085B, "spirv_structured_forward_jumps", true,
     "shader jumps as if and else"},
    {0x4D53085B, "alu_round_toward_zero", false,
     "vertex math with the host's rounding"},
    {0x4D53085B, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x4D53085B, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x4D53085B, "vulkan_fragment_shading_rate", true,
     "shading 4x draws in the 1x surface once per 2x2 pixels"},
    {0x4D53085B, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x4D53085B, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    {0x4D53085B, "vulkan_samples_as_pixels_coarse", true,
     "4x draws with textures into the 1x surface, once per 2x2 pixels"},
    {0x4D53085B, "vulkan_msaa_single_sample_storage", false,
     "per-sample data in 4x surfaces"},
    // Fable II: terrain alpha-blended layers rely on exact 20e4 float24 depth
    // quantization in the pixel shader to avoid transparent/missing ground.
    {0x4D5307F1, "depth_float24_convert_in_pixel_shader", true,
     "float24 depth quantization prevents transparent terrain"},
    // Spider-Man titles: screen-space / post-FX quads outside [0, 1] clip Z
    // require depth clamping rather than near/far clipping.
    {0x4156081C, "vulkan_depth_clamp_without_depth", true,
     "Spider-Man: Web of Shadows screen-space draws outside depth range"},
    {0x4156081C, "force_depth_clamp", true,
     "Spider-Man: Web of Shadows depth clamp"},
    {0x41560878, "vulkan_depth_clamp_without_depth", true,
     "Spider-Man: Shattered Dimensions screen-space draws outside depth range"},
    {0x41560878, "force_depth_clamp", true,
     "Spider-Man: Shattered Dimensions depth clamp"},
    {0x415608B1, "vulkan_depth_clamp_without_depth", true,
     "Spider-Man: Edge of Time screen-space draws outside depth range"},
    {0x415608B1, "force_depth_clamp", true,
     "Spider-Man: Edge of Time depth clamp"},
    // Peter Jackson's King Kong: inline APC delivery inside synchronous file
    // reads deadlocks the audio/streaming worker.
    {0x555307D3, "file_read_no_apc_inline", true,
     "prevent inline APC delivery freeze during file reads"},
    // WWE 2K14: ranged physical allocations must start at the requested low
    // bound without the 4 KiB offset or match start crashes.
    {0x545408B2, "ignore_offset_for_ranged_allocations", true,
     "crash as a match starts"},
    // WWE 2K15: ranged physical allocations must start at the requested low
    // bound without the 4 KiB offset or entering a match deadlocks (#174).
    {0x545408B6, "ignore_offset_for_ranged_allocations", true,
     "GuestScheduler deadlock / 0 FPS freeze entering a match (#174)"},
    // Battlefield 2: Modern Combat: reloads evicted EDRAM depth and uploads
    // from pages marked no-access.
    {0x454107DB, "depth_float24_convert_in_pixel_shader", true,
     "black flickering ground polygons"},
    {0x454107DB, "gpu_allow_invalid_upload_range", true,
     "black flickering ground polygons"},
    // Dead or Alive Xtreme 2: CPU reads back pages written by GPU resolves.
    {0x544307D2, "clear_memory_page_state", true,
     "garbled character select and intro"},
    // FIFA 16: stadium shadow mask readback requires fast resolve copy to RAM.
    {0x454109EE, "readback_resolve", "fast", "half of the pitch black"},
    // FIFA Street (2012): indoor pitch surfaces render with green/black colors
    // unless fast resolves are copied back to guest RAM (#114, #186).
    {0x4541097B, "readback_resolve", "fast",
     "indoor pitch surface requires fast resolve copy to RAM (#114, #186)"},
    // Halo 3: software round-toward-zero in vertex shaders causes tree foliage
    // and leaves to flicker between lit and dark shading every frame (#147).
    {0x4D5307E6, "alu_round_toward_zero", false,
     "vertex math with the host's rounding fixes foliage shading flicker (#147)"},
    // Naruto: Rise of a Ninja: its worker thread 0x18 starts (8265BB68) by
    // calling the routine at +0xEC of its object. When it ran on its
    // creator's CPU right after its creation, the object held the thread's id
    // but not yet the routine, and the call to address 0 crashed the game a
    // few seconds after boot: 5 of 11 launches with cooperative fibers. As
    // host threads, none in 5 launches, and 30 fps in 82% of a 6.5 minute
    // session (POCO F7, 2026-10-29).
    {0x555307E5, "guest_scheduler", false,
     "a new thread calls its routine before its creator stores it"},
    // Naruto: Rise of a Ninja: parking the poll loop at guest 822CBF18 causes
    // repeated 90-second XObject::Wait stalls and unserviced XMA audio kicks
    // (#78, confirmed freeze-free with park_memory_poll_loops = false).
    {0x555307E5, "park_memory_poll_loops", false,
     "parking memory poll loop at 822CBF18 causes repeated stalls (#78)"},
    // Fight Night Champion: Marketplace DLC packages stay locked even with
    // license_mask = -1 unless the signed-in profile reports SignedInToLive
    // with an online XUID and Live user flags/privileges (#132).
    {0x45410915, "live_signin", true,
     "DLCs require an Xbox Live-signed-in profile"},
    // Resonance of Fate: disabling software round-toward-zero and non-finite
    // safe fmul eliminates white triangle artifacts across scenes (#149).
    {0x53450839, "alu_round_toward_zero", false,
     "white triangle artifacts resolved with host rounding (#149)"},
    {0x53450839, "spirv_nonfinite_safe_fmul", false,
     "white triangle artifacts resolved without non-finite safe fmul (#149)"},
    // End of Eternity (Resonance of Fate JP/AS) and regional demo: mirror
    // 0x53450839 quirks until the BUG-20 soundness fix is verified on hardware
    // (#149).
    {0x53450832, "alu_round_toward_zero", false,
     "white triangle artifacts resolved with host rounding (#149)"},
    {0x53450832, "spirv_nonfinite_safe_fmul", false,
     "white triangle artifacts resolved without non-finite safe fmul (#149)"},
    {0x5345883C, "alu_round_toward_zero", false,
     "white triangle artifacts resolved with host rounding (#149)"},
    {0x5345883C, "spirv_nonfinite_safe_fmul", false,
     "white triangle artifacts resolved without non-finite safe fmul (#149)"},
    // DiRT 3: Turnip's sysmem intra-submission cache-flush hazard blows out
    // HDR rays/bloom on Adreno; sysmem,flushall fixes it cleanly at 30.03 FPS
    // under default readback_resolve="uma" (POCO F7 hardware isolation,
    // 2026-12-05). Proprietary Qualcomm/Mali drivers ignore TU_DEBUG.
    {0x434D083D, "turnip_debug", "sysmem,flushall",
     "Turnip sysmem intra-submission cache-flush hazard blows out HDR rays/bloom on Adreno; sysmem,flushall fixes it cleanly at 30 FPS under default uma"},
    // Marvel: Ultimate Alliance 2: VSM shadow maps (k_16_16, exponent bias +10)
    // resolve as signed integers and sample depth moments as integers,
    // eliminating the black plaza shadow carpet (unsigned_fraction_warn 4->0,
    // scaling_suppressed 8->0; POCO F7, 2026-12-05).
    {0x4156082F, "resolve_fixed16_bias_copies_integers", true,
     "VSM shadow maps (k_16_16, bias +10) resolve as signed integers"},
    {0x4156082F, "texture_integer_num_format", true,
     "VSM shadow maps sample depth moments as integers"},
    // Split/Second: on the Qualcomm proprietary driver, the host-mapped shared
    // memory path breaks loading / geometry; keep zero-copy enabled there
    // (dfdx047/Xenolith b1cbd0c49, Guard D9).
    {0x425607E7, "shared_memory_zero_copy_qualcomm", true,
     "the host-mapped shared memory path breaks it on Qualcomm proprietary",
     IsQualcommProprietaryDriver},
    // Gears of War: Judgment (UE3, synced from Xenolith e944cb8d)
    {0x4D530A26, "alu_round_toward_zero", false,
     "vertex math with the host's rounding"},
    {0x4D530A26, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x4D530A26, "spirv_ps_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in pixel shaders"},
    {0x4D530A26, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x4D530A26, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x4D530A26, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // Batman: Arkham Asylum (UE3, synced from Xenolith e944cb8d)
    {0x534307F6, "alu_round_toward_zero", false,
     "vertex math with the host's rounding"},
    {0x534307F6, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x534307F6, "spirv_ps_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in pixel shaders"},
    {0x534307F6, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x534307F6, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x534307F6, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // Assassin's Creed: Brotherhood (Anvil, synced from Xenolith e944cb8d)
    {0x5553085D, "alu_round_toward_zero", false,
     "vertex math with the host's rounding"},
    {0x5553085D, "spirv_vs_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in vertex shaders"},
    {0x5553085D, "spirv_ps_relaxed_math", int64_t(1),
     "no SM3 zero-multiply emulation in pixel shaders"},
    {0x5553085D, "spirv_texture_implicit_lod", true,
     "2D texture fetches with the host's LOD"},
    {0x5553085D, "vulkan_depth_4x_as_1x", true,
     "4x depth-only draws into the 1x surface of their samples"},
    {0x5553085D, "vulkan_samples_as_pixels_simple_ps", true,
     "4x draws with simple pixel shaders into the 1x surface"},
    // Portal: Still Alive (58410960, Source Engine): AppChooser_360.dll runs
    // twin XAudio mixer threads (CPU 4/5) that intermittently deadlock in a
    // spinlock at lr=8A013E94 before RelaunchTitle under inline lwarx/stwcx.
    // and back-to-back AAudio top-up bursts (Galaxy A55: 1/6 pass with default
    // vs 5/5 pass with a64_native_reserved_ops=false; Source Engine GPU/VGUI
    // rules live in kSourceEngineQuirks / kEngineProfiles below).
    {0x58410960, "a64_native_reserved_ops", false,
     "eliminates intermittent AppChooser_360.dll XAudio spinlock deadlock on "
     "startup/relaunch (lr=8A013E94)"},
    {0x58410960, "apu_pump_topup", false,
     "prevents 0 ms back-to-back XAudio callback bursts during AppChooser "
     "Bink/relaunch"},
    {0x58410960, "apu_adaptive_queue", false,
     "keeps steady 5.33 ms audio cadence during AppChooser relaunch"},
    // Resident Evil: Revelations (43430833, Capcom MT Framework):
    // Core MT Framework resolve/DCC rules live in kMtFrameworkEngineQuirks
    // [ENG-MTF] below. Layer 3 adds title-verified 2x1 hardware VRS on 1x 3D
    // depth-tested scene passes (2D/UI/HUD/post-FX kRectangleList stay 1x1).
    // Galaxy A55 static-camera A/B/A on Queen Zenobia Deck (2026-12-28):
    // 1280x720 passes 14.88 -> 12.31 ms even as GPU clock scales 1300 -> 1152
    // MHz, GPU busy 88.9% @ 1300 MHz (62C) -> 78.8% @ 1152 MHz (57C, -26% GPU
    // cycles, -5C), locked 30 FPS, pixel-sharp hair/weapons/HUD/minimap.
    {0x43430833, "vulkan_shading_rate", int64_t(1),
     "2x1 hardware VRS on Xclipse 530 (-26% GPU load, -5C on Queen Zenobia "
     "Deck)",
     IsMesaRadvDriver},
    {0x43430833, "vulkan_shading_rate_1x_3d", true,
     "allow 2x1 VRS on 1x 3D depth-tested draws (UI/2D/post-FX stay 1x1)",
     IsMesaRadvDriver},
    // Borderlands / GOTY (545407E7, Unreal Engine 3):
    // Core UE3 defaults live in Layer 2 kUnrealEngine3Quirks [ENG-UE3] below
    // (including hardware vkCmdCopyImage + HTILE for 1x kD24S8 depth resolves,
    // unified FPCR FTZ, fast VMX estimates, and 12-block/10-reg loop promo).
    // Layer 3 keeps title-specific compatibility & verified overrides measured
    // on Galaxy A55 / Exynos 1480 / Xclipse 530 RADV (Fyrestone A/B Arms 0..20):
    // - guest_scheduler=false eliminates the cooperative-fiber D3D9 deadlock;
    //   a64_park_spin_backoff=false avoids per-iteration CallNativeSafe
    //   overhead on short backoffs (+1.0 FPS) while XXH3-signed SpinPark on
    //   82C14338 parks 63.5% CPU in menus/loads with 0.0% overhead in gameplay.
    // - occlusion_query=fake + readback_resolve=none + submit_on_primary_buffer
    //   _end=false eliminate 431 BeginQuery, 104 CopyQueryPoolResults, 31
    //   unused 0-KB UMA readbacks, and 18 splits/fr (submissions 19.9 -> 4.0,
    //   rp_begins 82 -> 71).
    // - resolve_check_number_format=false unlocks DCC copy-only promotion +
    //   vkCmdCopyImage on UE3 640x360 k_16_16_FLOAT resolves (640x368 pass
    //   1.48 -> 1.27 ms/fr, -14%).
    // - 7e3->R11G11B10 + relaxed_math=9 + 2x2 VRS on 1x 3D passes (cel-shading
    //   outlines, neon WELCOME HDR, and HUD stay 1x1) drop GPU to 76-78% @
    //   1025-1300 MHz / 59-62C.
    {0x545407E7, "guest_scheduler", false,
     "eliminates cooperative-fiber D3D9 worker deadlock (F8000090, lr=82C143B8)"},
    {0x545407E7, "a64_park_spin_backoff", false,
     "avoids unconditional CallNativeSafe on short backoffs under host threads"},
    {0x545407E7, "spin_park_guest_functions", "82C14338:D4F10593374FE1D5",
     "Borderlands D3D9 GPU-wait loop (parks 63.5% CPU in menus/loads, 0% gameplay cost)"},
    {0x545407E7, "spin_park_mode", int64_t(1),
     "adaptive timed park with GPU progress wake for 82C14338"},
    {0x545407E7, "occlusion_query", "fake",
     "skip 431 HW BeginQuery + 104 CopyQueryPoolResults per frame"},
    {0x545407E7, "readback_resolve", "none",
     "skip 31 unused 0-KB UMA resolve readbacks per frame"},
    {0x545407E7, "submit_on_primary_buffer_end", false,
     "eliminates 18 mid-frame submission splits/fr (submissions 19.9 -> 4.0)"},
    {0x545407E7, "vulkan_drained_submission_draws", int64_t(0),
     "avoid extra mid-frame submission drains"},
    {0x545407E7, "resolve_check_number_format", false,
     "unlock vkCmdCopyImage + DCC on UE3 640x360 k_16_16_FLOAT resolves"},
    {0x545407E7, "spirv_ps_relaxed_math", int64_t(9),
     "relaxed math + FMA in UE3 pixel shaders"},
    {0x545407E7, "render_target_7e3_as_r11g11b10", true,
     "32 bpp B10G11R11 for 7e3 HDR scene color on Xclipse",
     IsMesaRadvDriver},
    {0x545407E7, "vulkan_shading_rate", int64_t(3),
     "2x2 hardware VRS on 1x 3D depth-tested draws (UI/HUD/cel-outlines stay 1x1)",
     IsMesaRadvDriver},
    {0x545407E7, "vulkan_shading_rate_1x_3d", true,
     "allow coarse VRS on 1x 3D depth-tested draws (UI/2D/cel-outlines stay 1x1)",
     IsMesaRadvDriver},
    {0x545407E7, "vulkan_direct_host_resolve_texture_only", true,
     "depth resolves stay in promoted textures on Xclipse",
     IsMesaRadvDriver},
    {0x545407E7, "vulkan_direct_host_resolve_color_texture_only", true,
     "color resolves stay in promoted textures on Xclipse",
     IsMesaRadvDriver},
    // Mini Ninjas (534307E4, IO Interactive Glacier Engine):
    // Core Glacier 1/2 defaults (software lwarx/stwcx., safe spin-backoff,
    // MSAA single-sample storage, 2x1 VRS, FP16 PS, depth copy_image, safe
    // UMA readbacks & primary-buffer submits) live in Layer 2
    // kGlacierEngineQuirks [ENG-GLC] so future Hitman / Kane & Lynch titles
    // inherit them automatically.
    // Layer 3 keeps ONLY Mini-Ninjas-specific overrides verified on Galaxy A55
    // / Exynos 1480 / Xclipse 530 RADV (2026-12-29, Hiro's House moving +
    // doorway cutscene + outdoor Ninja Village running):
    // - XXH3-signed SpinPark (mode=1) on sub_82429858 safely parks CPU 3 GPU
    //   wait (75% wait cycles); NEVER hook 824FF470 or 8243DBC0.
    // - xclipse_little_guest_cpu_mask=48 (0x30, CPUs 4 & 5) routes spinning
    //   Glacier worker threads (sub_824FF470) to idle Cortex-A55 Little cores,
    //   freeing 2 Cortex-A78 Big cores without altering spin timing.
    // - framerate_limit=30 locks Mini Ninjas to its native Xbox 360 30 FPS
    //   target: uncapped 60 FPS softlocks the porch doorway cutscene script on
    //   the steps before \Movies loads and pegs GPU @ 1300 MHz / 65C, whereas
    //   30 FPS (paired with Layer 2 apu_pump_topup=false &
    //   apu_adaptive_queue=false to prevent twin XAudio2 CPU 4/5 spinlock
    //   races) passes cleanly into outdoor Ninja Village at locked 29.5-30.0
    //   FPS, GPU 648-960 MHz / 45-52C, CPU 16-32% on Big cores.
    {0x534307E4, "spin_park_guest_functions", "82429858:E0501BCDA04EF77D",
     "Glacier GPU/sync wait on CPU 3 parks cleanly (824FF470 uses Little mask)"},
    {0x534307E4, "spin_park_mode", int64_t(1),
     "adaptive timed park with GPU progress wake for 82429858"},
    {0x534307E4, "xclipse_little_guest_cpu_mask", int64_t(48),
     "route spinning auxiliary Glacier workers (Guest CPU 4 & 5) to idle "
     "Cortex-A55 Little cores, freeing 2 Big cores without altering spin timing"},
    {0x534307E4, "framerate_limit", int64_t(30),
     "native 30 FPS target prevents 60 FPS porch cutscene softlock and keeps "
     "Xclipse 530 cool at 648-960 MHz / 45-52C"},
};

// Layer 2 — Reusable per-engine quirk profiles.
// Applied either early via fallback Title ID list (before Vulkan RT cache init)
// or dynamically via .xex / GAME:\ auto-detection (ApplyDetectedEngine).
// Strictly obeys Layer 4 (user per-game config) > Layer 3 (kQuirks Title ID)
// > Layer 2 (kEngineProfiles) > Layer 1 (kHostExactDefaults).
// Engine profiles never touch resolution, VSync, framerate limit, or driver.
struct EngineQuirkEntry {
  const char* cvar;
  QuirkValue value;
  const char* note;
  bool (*host_condition)() = nullptr;
};

struct EngineProfile {
  GameEngine engine;
  const uint32_t* fallback_titles;
  size_t fallback_title_count;
  const EngineQuirkEntry* quirks;
  size_t quirk_count;
};

// Valve Source Engine:
// - VGUI resolves small (< 64 KB) glyph textures and reads them back on CPU
//   immediately; readback_resolve="fast" avoids garbled text ("PFPPPIPPP" in
//   Portal, unreadable HUD in Left 4 Dead, dfdx047/Xenolith Guard D1).
// - Explicitly resets aggressive global UE3-oriented flags (7e3->R11G11B10,
//   relaxed PS math, single-sample MSAA storage) so Source's multi-pass HDR
//   lighting and portals never turn pitch-black even if the user selected
//   an aggressive global preset.
static constexpr uint32_t kSourceEngineTitles[] = {
    0x58410960,  // Portal: Still Alive
    0x4541080F,  // The Orange Box (Half-Life 2 / Portal / TF2)
    0x45410830,  // Left 4 Dead
    0x454108D4,  // Left 4 Dead 2
    0x45410912,  // Portal 2
};

static const EngineQuirkEntry kSourceEngineQuirks[] = {
    {"readback_resolve", "fast",
     "Source Engine VGUI glyph readback avoids garbled menu/HUD text"},
    {"occlusion_query", "fast",
     "Source Engine visibility culling uses real occlusion queries"},
    {"render_target_7e3_as_r11g11b10", false,
     "Source Engine 7e3 HDR passes require destination alpha and full 7e3 format"},
    {"spirv_ps_relaxed_math", int64_t(0),
     "Source Engine multi-pass shaders rely on SM3 0*inf=0 and exact math"},
    {"vulkan_msaa_single_sample_storage", false,
     "Source Engine MSAA passes require full sample storage"},
    {"msaa_4x_as_2x", false,
     "Source Engine MSAA passes require native sample count"},
    {"alpha_to_coverage_as_alpha_test", false,
     "Source Engine decals/transparencies require real alpha-to-coverage"},
};

// Unreal Engine 3 [ENG-UE3] universal profile:
// Shared engine-wide defaults verified across Gears of War 1 and Borderlands
// (plus auto-applied to all UE3 titles detected via .rdata:UnrealEngine3 /
// CookedXenon). Title-specific compatibility & aggressive overrides (7e3,
// readback_resolve=none, MSAA single-sample storage, guest_scheduler,
// submit_on_primary_buffer_end, 1x VRS, spin_park) belong in Layer 3 (kQuirks).
static constexpr uint32_t kUnrealEngine3Titles[] = {
    0x4D5307D5,  // Gears of War 1
    0x545407E7,  // Borderlands / GOTY
    0x4D530A26,  // Gears of War: Judgment
    0x534307F6,  // Batman: Arkham Asylum
};

static const EngineQuirkEntry kUnrealEngine3Quirks[] = {
    {"a64_unified_fpcr_ftz", true,
     "UE3 unified FPCR FTZ eliminates serializing msr FPCR flushes and 12-insn "
     "lfs/stfs mode checks"},
    {"a64_fast_vmx_estimates", true,
     "UE3 inline NEON frsqrte+frsqrts / frecpe+frecps for VMX vector math"},
    {"a64_loop_promote_max_blocks", int64_t(12),
     "UE3 promotes context regs across multi-branch (<=12 block) culling loops"},
    {"a64_loop_promote_max_regs", int64_t(10),
     "UE3 pins up to 10 GPR/VEC context regs per hot loop on ARM64"},
    {"inline_leaf_max_instructions", int64_t(64),
     "UE3 inlines medium vector/math leaf helpers to cut call overhead"},
    {"alu_round_toward_zero", false,
     "UE3 vertex math with host rounding (engine-safe default)"},
    {"spirv_vs_relaxed_math", int64_t(1),
     "UE3 skips SM3 zero-multiply emulation in vertex shaders (finite-exact)"},
    {"spirv_texture_implicit_lod", true,
     "UE3 2D texture fetches with host implicit LOD"},
    {"shm_unwatch_decay_frames", int64_t(8),
     "UE3 stabilizes dynamic vertex/index buffer unwatch windows across frames"},
    {"spirv_ps_relaxed_precision", int64_t(2),
     "UE3 selective dataflow-guarded FP16 RelaxedPrecision for PS color/lighting "
     "on Xclipse",
     IsMesaRadvDriver},
    {"vulkan_shading_rate", int64_t(1),
     "UE3 2x1 hardware VRS on multisampled 3D scene passes on Xclipse (1x "
     "passes stay 1x1 unless title opts into vulkan_shading_rate_1x_3d)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_copy_image", true,
     "UE3 1x color resolves copy via hardware vkCmdCopyImage on Xclipse",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_depth_copy_image", true,
     "UE3 1x kD24S8->k_24_8 depth resolves copy via hardware vkCmdCopyImage "
     "(preserves HTILE on Xclipse; kD24FS8 stays on compute resolve)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_dcc_textures", true,
     "UE3 >=512px copy-image resolve targets preserve RDNA2 hardware DCC",
     IsMesaRadvDriver},
};

// Capcom MT Framework [ENG-MTF]:
// Deferred/post-FX pipeline emits many 1x 1280x720 & 640x360 k_8_8_8_8
// (copy_dest_swap=1) / k_2_10_10_10 color resolves and 1280x720 / 1024x1024
// depth resolves consumed on GPU while keeping readback_resolve="uma" safe for
// small CPU readbacks (~111 KB/fr). Verified on Galaxy A55 / Xclipse 530 RADV
// (Resident Evil: Revelations, 2026-12-28): texture-only + vkCmdCopyImage
// (R<->B hardware VkComponentMapping) + Frame-0 DCC promotion cuts Title
// gpu_exec 30.90 -> 27.70 ms and Deck resolves 8.32 -> 6.81 ms/fr (-18.1%),
// pixel-identical. Keeps spirv_ps_relaxed_math=0 (relaxed=9 regressed +0.36ms).
static constexpr uint32_t kMtFrameworkTitles[] = {
    0x43430833,  // Resident Evil: Revelations
    0x434307D4,  // Resident Evil 5
    0x43430819,  // Resident Evil 6
    0x434307DF,  // Devil May Cry 4
    0x434307D2,  // Dead Rising
    0x43430814,  // Dragon's Dogma / Dark Arisen
    0x434307D3,  // Lost Planet: Extreme Condition
    0x434307ED,  // Lost Planet 2
};

static const EngineQuirkEntry kMtFrameworkEngineQuirks[] = {
    {"spirv_vs_relaxed_math", int64_t(1),
     "MT Framework skips SM3 zero-multiply emulation in vertex shaders "
     "(finite-exact)"},
    {"spirv_texture_implicit_lod", true,
     "MT Framework 2D texture fetches with host implicit LOD"},
    {"spirv_ps_relaxed_math", int64_t(0),
     "MT Framework keeps exact SM3 PS math (relaxed=9 regressed +0.36 ms/fr)"},
    {"vulkan_direct_host_resolve_texture_only", true,
     "MT Framework depth/shadow resolves stay in promoted textures on Xclipse",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_color_texture_only", true,
     "MT Framework color resolves stay in promoted textures (readback_resolve "
     "stays uma)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_copy_image", true,
     "MT Framework 1x color resolves copy via vkCmdCopyImage (R<->B via "
     "hardware VkComponentMapping)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_dcc_textures", true,
     "MT Framework >=512px copy-image resolve targets keep RDNA2 hardware DCC "
     "from frame 1",
     IsMesaRadvDriver},
};

// XNA Framework [ENG-XNA] compatibility guard against aggressive global presets.
static const EngineQuirkEntry kXnaEngineQuirks[] = {
    {"render_target_7e3_as_r11g11b10", false,
     "XNA titles require full 7e3 render target format and alpha"},
    {"spirv_ps_relaxed_math", int64_t(0),
     "XNA shaders keep exact SM3 pixel shader math"},
    {"vulkan_msaa_single_sample_storage", false,
     "XNA titles keep native MSAA sample storage"},
};

// Unity [ENG-UNI] conservative defaults.
static const EngineQuirkEntry kUnityEngineQuirks[] = {
    {"spirv_vs_relaxed_math", int64_t(1),
     "Unity skips SM3 zero-multiply emulation in vertex shaders (finite-exact)"},
    {"spirv_texture_implicit_lod", true,
     "Unity 2D texture fetches with host implicit LOD"},
};

// CryEngine [ENG-CRY] conservative defaults.
static const EngineQuirkEntry kCryEngineQuirks[] = {
    {"alu_round_toward_zero", false,
     "CryEngine vertex math with host rounding (engine-safe default)"},
    {"spirv_vs_relaxed_math", int64_t(1),
     "CryEngine skips SM3 zero-multiply emulation in vertex shaders"},
    {"spirv_texture_implicit_lod", true,
     "CryEngine 2D texture fetches with host implicit LOD"},
};

// Rockstar RAGE [ENG-RAGE] conservative defaults.
static const EngineQuirkEntry kRageEngineQuirks[] = {
    {"spirv_vs_relaxed_math", int64_t(1),
     "RAGE skips SM3 zero-multiply emulation in vertex shaders (finite-exact)"},
    {"spirv_texture_implicit_lod", true,
     "RAGE 2D texture fetches with host implicit LOD"},
};

// IO Interactive Glacier Engine 1 & 2 [ENG-GLC] (auto-detected via
// GAME:\XBox2_Def.str, GAME:\runtime\common, or .rdata ZRenderDevice /
// ZEngineDataBase / ZResourceManager / ZHM5MainCamera, plus early Title ID
// fallback for Hitman, Kane & Lynch, and Mini Ninjas so startup-only CPU/JIT
// stability cvars apply before A64 backend compilation).
// Verified on Mini Ninjas (534307E4, Galaxy A55 / Xclipse 530 RADV, 2026-12-29):
// - Software lwarx/stwcx. (a64_native_reserved_ops=false) + steady 5.33 ms
//   audio cadence (apu_pump_topup=false, apu_adaptive_queue=false) + default
//   CPU JIT eliminates both the twin XAudio2 CPU 4/5 empty-list dereference
//   (0x4000DEBC -> Code fetch fault 0x3F800000/0x04000000 at LR=824F9CB4) and
//   the Bink/transition recursive spinlock livelock (0x82E63034 rec overflow).
// - Keeps readback_resolve="uma", submit_on_primary_buffer_end=true, and
//   occlusion_query="fast" because Glacier reads back 246-1109 KB on area
//   transitions and deadlocks in XThread0022 (lr=82429860) when skipped.
// - Keeps color_texture_only=false and resolve_copy_image=false because
//   Glacier's 4-band predicated tiling (320x720 x 4 -> 1280x720 swapped-rb)
//   requires host shared-memory partial compute resolves to stay visible.
static constexpr uint32_t kGlacierEngineTitles[] = {
    0x534307E4,  // Mini Ninjas (Glacier 1)
    0x534307DB,  // Hitman: Blood Money (Glacier 1)
    0x53510804,  // Hitman: Absolution (Glacier 2)
    0x5351081C,  // Hitman HD Pack / Trilogy (Glacier 1)
    0x534307E0,  // Kane & Lynch: Dead Men (Glacier 1)
    0x534307F8,  // Kane & Lynch 2: Dog Days (Glacier 2)
};

static const EngineQuirkEntry kGlacierEngineQuirks[] = {
    {"a64_native_reserved_ops", false,
     "Glacier uses software lwarx/stwcx. to prevent twin XAudio2 CPU 4/5 "
     "spinlock races (0x82E63034 / 0x4000DEBC -> 0x3F800000 fault)"},
    {"a64_park_spin_backoff", false,
     "Glacier keeps raw spin-backoff cadence on cooperative job queues"},
    {"apu_pump_topup", false,
     "Glacier disables 0 ms back-to-back XAudio callback bursts that corrupt "
     "the twin CPU 4/5 mixer spinlock during Bink/menu transitions"},
    {"apu_adaptive_queue", false,
     "Glacier keeps steady 5.33 ms audio cadence during scene/Bink transitions"},
    {"shm_unwatch_decay_frames", int64_t(8),
     "Glacier stabilizes dynamic vertex/index buffer unwatch windows across "
     "frames"},
    {"spirv_vs_relaxed_math", int64_t(1),
     "Glacier skips SM3 zero-multiply emulation in vertex shaders "
     "(finite-exact)"},
    {"spirv_texture_implicit_lod", true,
     "Glacier 2D texture fetches with host implicit LOD"},
    {"spirv_ps_relaxed_precision", int64_t(2),
     "Glacier selective FP16 RelaxedPrecision for PS color/lighting on Xclipse",
     IsMesaRadvDriver},
    {"vulkan_shading_rate", int64_t(1),
     "Glacier 2x1 hardware VRS on multisampled 3D scene passes on Xclipse",
     IsMesaRadvDriver},
    {"vulkan_msaa_single_sample_storage", true,
     "Glacier single-sample storage for 4x MSAA predicated-tiling bands on "
     "Xclipse (-51% pass cycles, full DCC)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_texture_only", true,
     "Glacier depth resolves stay in promoted textures on Xclipse (color stays "
     "off to preserve 4-band swapped-rb partial resolves)",
     IsMesaRadvDriver},
    {"vulkan_direct_host_resolve_depth_copy_image", true,
     "Glacier 1x kD24S8 depth resolves copy via hardware vkCmdCopyImage "
     "(preserves HTILE on Xclipse; -63% depth resolve cycles)",
     IsMesaRadvDriver},
};

static const EngineProfile kEngineProfiles[] = {
    {GameEngine::kSource, kSourceEngineTitles, std::size(kSourceEngineTitles),
     kSourceEngineQuirks, std::size(kSourceEngineQuirks)},
    {GameEngine::kUnrealEngine3, kUnrealEngine3Titles,
     std::size(kUnrealEngine3Titles), kUnrealEngine3Quirks,
     std::size(kUnrealEngine3Quirks)},
    {GameEngine::kMtFramework, kMtFrameworkTitles,
     std::size(kMtFrameworkTitles), kMtFrameworkEngineQuirks,
     std::size(kMtFrameworkEngineQuirks)},
    {GameEngine::kXna, nullptr, 0, kXnaEngineQuirks,
     std::size(kXnaEngineQuirks)},
    {GameEngine::kUnity, nullptr, 0, kUnityEngineQuirks,
     std::size(kUnityEngineQuirks)},
    {GameEngine::kCryEngine, nullptr, 0, kCryEngineQuirks,
     std::size(kCryEngineQuirks)},
    {GameEngine::kRage, nullptr, 0, kRageEngineQuirks,
     std::size(kRageEngineQuirks)},
    {GameEngine::kGlacier, kGlacierEngineTitles,
     std::size(kGlacierEngineTitles), kGlacierEngineQuirks,
     std::size(kGlacierEngineQuirks)},
};

static bool EngineProfileMatchesTitle(const EngineProfile& profile,
                                      uint32_t title_id) {
  for (size_t i = 0; i < profile.fallback_title_count; ++i) {
    if (profile.fallback_titles[i] == title_id) {
      return true;
    }
  }
  return false;
}

static const EngineProfile* FindEngineProfile(GameEngine engine) {
  for (const auto& profile : kEngineProfiles) {
    if (profile.engine == engine) {
      return &profile;
    }
  }
  return nullptr;
}

// Layer 1 — Mathematically exact, host-driver-scoped GPU optimizations applied
// to ALL titles on matching drivers unless overridden by global config,
// Layer 2 (engine profile), Layer 3 (Title ID quirk), or Layer 4 (user config).
static const Quirk kHostExactDefaults[] = {
    {0, "vulkan_spirv_structured_forward_cf", true,
     "structured forward control flow in Vulkan SPIR-V on RADV/Xclipse",
     IsMesaRadvDriver},
    {0, "vulkan_skip_aniso_without_mipmaps", true,
     "skip anisotropic filtering on single-mip textures on RADV/Xclipse",
     IsMesaRadvDriver},
    {0, "texture_partial_reload", true,
     "reload only dirty texture mip/layer ranges on RADV/Xclipse",
     IsMesaRadvDriver},
    {0, "transfer_cleared_sources_as_clears", true,
     "emit clears instead of EDRAM transfers from cleared sources on RADV",
     IsMesaRadvDriver},
    {0, "vulkan_skip_unused_stencil_resolve", true,
     "skip stencil fetch in depth resolves when stencil is unused on RADV",
     IsMesaRadvDriver},
    {0, "vulkan_resolve_clear_in_guest_pass", true,
     "fold resolve clears into guest render pass on RADV/Xclipse",
     IsMesaRadvDriver},
    {0, "vulkan_texture_load_to_image", true,
     "untile textures directly into images without staging texcopy on RADV",
     IsMesaRadvDriver},
    {0, "vulkan_direct_host_resolve_format_alias", true,
     "bit-exact pack-format override avoids EDRAM dump on aliased color "
     "resolves on RADV/Xclipse",
     IsMesaRadvDriver},
    {0, "vulkan_direct_host_resolve_depth_owned_rects", true,
     "drop stale aliased color padding tiles from owned depth resolves on RADV",
     IsMesaRadvDriver},
    {0, "vulkan_memoize_system_constants", true,
     "memoize UpdateSystemConstantValues dirty groups on RADV/Xclipse",
     IsMesaRadvDriver},
};

static bool CanApplyHostDefault(const Quirk& quirk) {
  if (!cvar::ConfigVars) {
    return false;
  }
  auto it = cvar::ConfigVars->find(quirk.cvar);
  if (it == cvar::ConfigVars->end()) {
    return false;
  }
  const auto* config_var = static_cast<const cvar::IConfigVar*>(it->second);
  // Respect any higher layer already applied and any non-default global/CLI
  // value explicitly chosen by the user.
  const bool cvar_at_default =
      !config_var->from_game_config() &&
      config_var->effective_value() == config_var->default_value();
  std::lock_guard<std::mutex> lock(QuirkStateMutex());
  return LayerPrecedence().CanApply(
      quirk.cvar, QuirkLayer::kLayer1HostDefault, cvar_at_default);
}

// Returns true if Layer 3 (kQuirks) defines an active override for (title_id,
// cvar), guaranteeing Layer 2 never clobbers a per-title exception even if
// ApplyDetectedEngine() runs before ApplyDeferredHostQuirks().
static bool HasActiveTitleQuirkForCvar(uint32_t title_id, const char* cvar) {
  if (!title_id || !cvar || !cvar[0]) {
    return false;
  }
  for (const auto& quirk : kQuirks) {
    if (quirk.title_id != title_id || std::strcmp(quirk.cvar, cvar) != 0) {
      continue;
    }
    if (!quirk.host_condition || quirk.host_condition()) {
      return true;
    }
  }
  return false;
}

// Same path/priority as a per-game config file.
static bool ApplyOne(const Quirk& quirk) {
  if (!cvar::ConfigVars) {
    return false;
  }
  if (quirk.host_condition && !quirk.host_condition()) {
    return false;
  }
  if (std::strcmp(quirk.cvar, "vulkan_texture_load_to_image") == 0 &&
      std::holds_alternative<bool>(quirk.value) && std::get<bool>(quirk.value) &&
      !IsTurnipAdreno750OrNewer() && !IsMesaRadvDriver()) {
    XELOGI("Skipping game quirk '{}' for {:08X}: preserving AFBC/UBWC outside "
           "Turnip Adreno >= 750 and Mesa RADV",
           quirk.cvar, quirk.title_id);
    return false;
  }
  auto it = cvar::ConfigVars->find(quirk.cvar);
  if (it == cvar::ConfigVars->end()) {
    XELOGW("Game quirk for {:08X} references unknown cvar '{}'", quirk.title_id,
           quirk.cvar);
    return false;
  }
  auto* config_var = static_cast<cvar::IConfigVar*>(it->second);
  std::visit(
      [config_var](auto&& value) {
        using V = std::decay_t<decltype(value)>;
        if constexpr (std::is_same_v<V, const char*>) {
          toml::value<std::string> node{std::string(value)};
          config_var->LoadGameConfigValue(&node);
        } else {
          toml::value<V> node{value};
          config_var->LoadGameConfigValue(&node);
        }
      },
      quirk.value);
  return true;
}

// Shared Layer-2 applicator used by early Title-ID fallback, deferred host
// re-evaluation, and default dynamic .xex auto-detection.
static size_t ApplyEngineProfileEntries(const EngineProfile& profile,
                                        uint32_t title_id, bool host_only,
                                        const char* log_prefix) {
  size_t applied = 0;
  for (size_t i = 0; i < profile.quirk_count; ++i) {
    const auto& entry = profile.quirks[i];
    if (host_only && !entry.host_condition) {
      continue;
    }
    if (entry.host_condition && !entry.host_condition()) {
      continue;
    }
    QuirkLayer blocked_by = QuirkLayer::kNone;
    {
      std::lock_guard<std::mutex> lock(QuirkStateMutex());
      if (!LayerPrecedence().CanApply(entry.cvar, QuirkLayer::kLayer2Engine)) {
        blocked_by = LayerPrecedence().OwnerOf(entry.cvar);
      }
    }
    if (blocked_by != QuirkLayer::kNone) {
      XELOGI("Skipping engine quirk [{}] '{}' for {:08X}: overridden by {}",
             GameEngineCode(profile.engine), entry.cvar, title_id,
             QuirkLayerName(blocked_by));
      continue;
    }
    if (HasActiveTitleQuirkForCvar(title_id, entry.cvar)) {
      XELOGI("Skipping engine quirk [{}] '{}' for {:08X}: overridden by {}",
             GameEngineCode(profile.engine), entry.cvar, title_id,
             QuirkLayerName(QuirkLayer::kLayer3Title));
      continue;
    }
    Quirk q{title_id, entry.cvar, entry.value, entry.note,
            entry.host_condition};
    if (ApplyOne(q)) {
      {
        std::lock_guard<std::mutex> lock(QuirkStateMutex());
        LayerPrecedence().Record(q.cvar, QuirkLayer::kLayer2Engine);
      }
      XELOGI("{} [{}] ({}) for {:08X}: {} ({})", log_prefix,
             GameEngineCode(profile.engine), GameEngineName(profile.engine),
             title_id, q.cvar, q.note);
      ++applied;
    }
  }
  return applied;
}

size_t Apply(uint32_t title_id) {
  {
    std::lock_guard<std::mutex> lock(QuirkStateMutex());
    g_active_quirk_title_id = title_id;
    g_detected_engine = GameEngine::kUnknown;
    LayerPrecedence().Reset();
    AppliedEngineProfiles().clear();
  }
  size_t applied = 0;
  // Layer 2 (early Title ID fallback so startup-only RT/CPU cvars apply before
  // Vulkan/A64 setup; unknown titles are handled by default auto-detection in
  // ApplyDetectedEngine() right after .xex load).
  for (const auto& profile : kEngineProfiles) {
    if (!EngineProfileMatchesTitle(profile, title_id)) {
      continue;
    }
    applied += ApplyEngineProfileEntries(profile, title_id, /*host_only=*/false,
                                         "Engine quirk");
    std::lock_guard<std::mutex> lock(QuirkStateMutex());
    AppliedEngineProfiles().insert(static_cast<uint8_t>(profile.engine));
    if (g_detected_engine == GameEngine::kUnknown) {
      g_detected_engine = profile.engine;
    }
  }
  // Layer 3 (Title ID exceptions — strictly overrides Layer 2).
  for (const auto& quirk : kQuirks) {
    if (quirk.title_id != title_id) {
      continue;
    }
    if (ApplyOne(quirk)) {
      {
        std::lock_guard<std::mutex> lock(QuirkStateMutex());
        LayerPrecedence().Record(quirk.cvar, QuirkLayer::kLayer3Title);
      }
      XELOGI("Game quirk for {:08X}: {} ({})", title_id, quirk.cvar,
             quirk.note);
      ++applied;
    }
  }
  return applied;
}

void RecordUserGameConfigOverride(const char* cvar_name) {
  if (!cvar_name || !cvar_name[0]) {
    return;
  }
  std::lock_guard<std::mutex> lock(QuirkStateMutex());
  LayerPrecedence().Record(cvar_name, QuirkLayer::kLayer4UserGameConfig);
}

size_t ApplyDeferredHostQuirks() {
  uint32_t title_id = 0;
  GameEngine detected_engine = GameEngine::kUnknown;
  {
    std::lock_guard<std::mutex> lock(QuirkStateMutex());
    title_id = g_active_quirk_title_id;
    detected_engine = g_detected_engine;
  }
  size_t applied = 0;
  // Layer 1 (Global / Hardware exact defaults).
  for (const auto& quirk : kHostExactDefaults) {
    if (!CanApplyHostDefault(quirk)) {
      continue;
    }
    if (ApplyOne(quirk)) {
      {
        std::lock_guard<std::mutex> lock(QuirkStateMutex());
        LayerPrecedence().Record(quirk.cvar, QuirkLayer::kLayer1HostDefault);
      }
      XELOGI("Host exact default for {:08X}: {} ({})", title_id, quirk.cvar,
             quirk.note);
      ++applied;
    }
  }
  if (!title_id) {
    return applied;
  }
  // Layer 2 (deferred host-conditioned engine quirks — applies to both
  // auto-detected engines and Title-ID fallback matches, never beating Layer 3/4).
  for (const auto& profile : kEngineProfiles) {
    if (profile.engine != detected_engine &&
        !EngineProfileMatchesTitle(profile, title_id)) {
      continue;
    }
    applied += ApplyEngineProfileEntries(profile, title_id, /*host_only=*/true,
                                         "Deferred host engine quirk");
  }
  // Layer 3 (deferred host-conditioned Title ID quirks — overrides Layer 1/2,
  // never beats Layer 4).
  for (const auto& quirk : kQuirks) {
    if (quirk.title_id != title_id || !quirk.host_condition) {
      continue;
    }
    if (!quirk.host_condition()) {
      continue;
    }
    QuirkLayer blocked_by = QuirkLayer::kNone;
    {
      std::lock_guard<std::mutex> lock(QuirkStateMutex());
      if (!LayerPrecedence().CanApply(quirk.cvar, QuirkLayer::kLayer3Title)) {
        blocked_by = LayerPrecedence().OwnerOf(quirk.cvar);
      }
    }
    if (blocked_by != QuirkLayer::kNone) {
      XELOGI("Skipping deferred host quirk '{}' for {:08X}: overridden by {}",
             quirk.cvar, title_id, QuirkLayerName(blocked_by));
      continue;
    }
    if (ApplyOne(quirk)) {
      {
        std::lock_guard<std::mutex> lock(QuirkStateMutex());
        LayerPrecedence().Record(quirk.cvar, QuirkLayer::kLayer3Title);
      }
      XELOGI("Deferred host game quirk for {:08X}: {} ({})", title_id,
             quirk.cvar, quirk.note);
      ++applied;
    }
  }
  return applied;
}

size_t ApplyDetectedEngine(uint32_t title_id, GameEngine engine,
                           const char* reason) {
  if (engine == GameEngine::kUnknown) {
    return 0;
  }
  bool already_applied = false;
  {
    std::lock_guard<std::mutex> lock(QuirkStateMutex());
    g_detected_engine = engine;
    already_applied =
        AppliedEngineProfiles().count(static_cast<uint8_t>(engine)) > 0;
    if (!already_applied) {
      AppliedEngineProfiles().insert(static_cast<uint8_t>(engine));
    }
  }
  if (already_applied) {
    XELOGI("Engine detected for {:08X}: [{}] {} (via {}, profile already active)",
           title_id, GameEngineCode(engine), GameEngineName(engine),
           reason ? reason : "unknown");
    return 0;
  }
  const EngineProfile* profile = FindEngineProfile(engine);
  if (!profile) {
    XELOGI("Engine detected for {:08X}: [{}] {} (via {}, no profile entries)",
           title_id, GameEngineCode(engine), GameEngineName(engine),
           reason ? reason : "unknown");
    return 0;
  }
  XELOGI("Engine detected for {:08X}: [{}] {} (via {})", title_id,
         GameEngineCode(engine), GameEngineName(engine),
         reason ? reason : "unknown");
  return ApplyEngineProfileEntries(*profile, title_id, /*host_only=*/false,
                                   "Auto-detected engine quirk");
}

GameEngine GetDetectedEngine() {
  std::lock_guard<std::mutex> lock(QuirkStateMutex());
  return g_detected_engine;
}

uint32_t ActiveTitleId() {
  std::lock_guard<std::mutex> lock(QuirkStateMutex());
  return g_active_quirk_title_id;
}

}  // namespace game_quirks
}  // namespace xe
