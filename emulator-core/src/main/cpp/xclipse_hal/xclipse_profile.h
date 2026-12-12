// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#ifndef XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_PROFILE_H_
#define XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_PROFILE_H_

#include <atomic>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace xclipse_hal {

enum class XclipseModel : uint8_t {
  kNone = 0,
  k530,
  k540,
  k550,
  k920,
  k940,
  k950,
  k960,
  kUnknown,
};

struct XclipseChipProfile {
  XclipseModel model;
  const char* name;
  const char* codename;
  const char* soc_prefix;
  uint8_t compute_units;
  bool default_pbb;
  bool default_dcc;
  bool needs_full_db_flush;
  bool needs_nopf;
  bool has_broken_rt;
  bool needs_llc_policy;
};

// Override values for RADV switches: -1 = auto (chip default), 0 = off, 1 = on.
struct RadvEnvOverrides {
  int pbb = -1;
  int dcc = -1;
  int nggc = -1;
  int perf_log = 0;
};

// Single source of truth for Samsung Xclipse GPU quirks aligned with radv-xclipse
// (ac_gpu_info.c: PBB on for 530/540/550/920/940/950; off for 960 at 1080p).
inline constexpr XclipseChipProfile kXclipseProfiles[] = {
    {XclipseModel::kNone, "none", "-", "", 0, false, true, false, false, false, false},
    {XclipseModel::k530, "Xclipse 530", "TITAN", "s5e8845", 2, true, true, true, false, false, false},
    {XclipseModel::k540, "Xclipse 540", "ARIEL", "s5e8855", 4, true, true, false, true, false, false},
    {XclipseModel::k550, "Xclipse 550", "TRITON", "s5e8865", 4, true, true, false, true, false, false},
    {XclipseModel::k920, "Xclipse 920", "VANGOGHLITE", "s5e9925", 6, true, true, false, false, false, false},
    {XclipseModel::k940, "Xclipse 940", "MAGELLAN CARL", "s5e9945", 12, true, true, false, true, false, false},
    {XclipseModel::k950, "Xclipse 950", "GALILEO", "s5e9955", 16, true, true, false, true, true, false},
    {XclipseModel::k960, "Xclipse 960", "JUNO", "s5e9965", 16, false, true, false, true, true, true},
    {XclipseModel::kUnknown, "Xclipse", "UNKNOWN", "", 2, false, true, false, true, false, false},
};

const XclipseChipProfile& GetXclipseProfile(XclipseModel model);

// Pure detection helpers (host-testable).
XclipseModel DetectXclipseModelFromSoc(std::string_view soc_model);
XclipseModel DetectXclipseModelFromGpuName(std::string_view gpu_name);

// Probes Android ro.soc.model, sysfs gpu_model, and /dev/sgpu.
XclipseModel DetectCurrentXclipseModel();
bool IsXclipseHost();

// Thread-safe runtime overrides updated from Kotlin UI via JNI prior to boot.
void SetRuntimeRadvOverrides(int pbb, int dcc, int nggc, int perf_log);
RadvEnvOverrides GetRuntimeRadvOverrides();

// Builds (env_var, value) pairs for radv-xclipse without mutating process env.
std::vector<std::pair<std::string, std::string>> BuildRadvEnvEntries(
    XclipseModel model, const RadvEnvOverrides& overrides);

// Applies RADV/Mesa Xclipse environment variables prior to dlopen/vkCreateInstance.
void ApplyXclipseDriverEnvironment(XclipseModel model, const RadvEnvOverrides& overrides);

}  // namespace xclipse_hal

#endif  // XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_PROFILE_H_
