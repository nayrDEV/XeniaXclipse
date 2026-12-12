// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#include "xclipse_profile.h"

#include <cctype>
#include <cstdlib>
#include <fstream>
#include <iterator>

#if defined(__ANDROID__)
#include <android/log.h>
#include <sys/system_properties.h>
#include <unistd.h>
#endif

namespace xclipse_hal {
namespace {

std::atomic<int> g_override_pbb{-1};
std::atomic<int> g_override_dcc{-1};
std::atomic<int> g_override_nggc{-1};
std::atomic<int> g_override_perf_log{0};

std::string ToLowerAscii(std::string_view text) {
  std::string out;
  out.reserve(text.size());
  for (unsigned char ch : text) {
    out.push_back(static_cast<char>(std::tolower(ch)));
  }
  return out;
}

int ResolveKnob(int override_val, bool chip_default) {
  if (override_val == 0 || override_val == 1) {
    return override_val;
  }
  return chip_default ? 1 : 0;
}

#if defined(__ANDROID__)
std::string ReadSystemProperty(const char* name) {
  char buf[PROP_VALUE_MAX] = {};
  const int len = __system_property_get(name, buf);
  return len > 0 ? std::string(buf, static_cast<size_t>(len)) : std::string();
}

std::string ReadTextFile(const char* path) {
  std::ifstream file(path);
  if (!file.is_open()) {
    return {};
  }
  return std::string(std::istreambuf_iterator<char>(file), {});
}
#endif

}  // namespace

const XclipseChipProfile& GetXclipseProfile(XclipseModel model) {
  const auto index = static_cast<size_t>(model);
  if (index < std::size(kXclipseProfiles)) {
    return kXclipseProfiles[index];
  }
  return kXclipseProfiles[static_cast<size_t>(XclipseModel::kUnknown)];
}

XclipseModel DetectXclipseModelFromSoc(std::string_view soc_model) {
  if (soc_model.empty()) {
    return XclipseModel::kNone;
  }
  const std::string lower = ToLowerAscii(soc_model);
  if (lower.find("s5e9935") != std::string::npos) {
    return XclipseModel::k920;  // Exynos 2200 variants share VANGOGHLITE Xclipse 920.
  }
  for (const auto& entry : kXclipseProfiles) {
    if (entry.soc_prefix[0] != '\0' && lower.find(entry.soc_prefix) != std::string::npos) {
      return entry.model;
    }
  }
  return XclipseModel::kNone;
}

XclipseModel DetectXclipseModelFromGpuName(std::string_view gpu_name) {
  if (gpu_name.empty()) {
    return XclipseModel::kNone;
  }
  const std::string lower = ToLowerAscii(gpu_name);
  if (lower.find("xclipse") == std::string::npos && lower.find("radv titan") == std::string::npos) {
    return XclipseModel::kNone;
  }
  static constexpr std::pair<const char*, XclipseModel> kTokens[] = {
      {"920", XclipseModel::k920}, {"530", XclipseModel::k530}, {"titan", XclipseModel::k530},
      {"940", XclipseModel::k940}, {"540", XclipseModel::k540}, {"550", XclipseModel::k550},
      {"950", XclipseModel::k950}, {"960", XclipseModel::k960},
  };
  for (const auto& [token, model] : kTokens) {
    if (lower.find(token) != std::string::npos) {
      return model;
    }
  }
  return XclipseModel::kUnknown;
}

XclipseModel DetectCurrentXclipseModel() {
#if defined(__ANDROID__)
  const XclipseModel from_gpu = DetectXclipseModelFromGpuName(ReadTextFile("/sys/kernel/gpu/gpu_model"));
  if (from_gpu != XclipseModel::kNone) {
    return from_gpu;
  }
  const XclipseModel from_soc = DetectXclipseModelFromSoc(ReadSystemProperty("ro.soc.model"));
  if (from_soc != XclipseModel::kNone) {
    return from_soc;
  }
  if (access("/dev/sgpu", F_OK) == 0) {
    return XclipseModel::kUnknown;
  }
#endif
  return XclipseModel::kNone;
}

bool IsXclipseHost() {
  return DetectCurrentXclipseModel() != XclipseModel::kNone;
}

void SetRuntimeRadvOverrides(int pbb, int dcc, int nggc, int perf_log) {
  g_override_pbb.store(pbb, std::memory_order_relaxed);
  g_override_dcc.store(dcc, std::memory_order_relaxed);
  g_override_nggc.store(nggc, std::memory_order_relaxed);
  g_override_perf_log.store(perf_log, std::memory_order_relaxed);
}

RadvEnvOverrides GetRuntimeRadvOverrides() {
  return RadvEnvOverrides{
      .pbb = g_override_pbb.load(std::memory_order_relaxed),
      .dcc = g_override_dcc.load(std::memory_order_relaxed),
      .nggc = g_override_nggc.load(std::memory_order_relaxed),
      .perf_log = g_override_perf_log.load(std::memory_order_relaxed),
  };
}

std::vector<std::pair<std::string, std::string>> BuildRadvEnvEntries(
    XclipseModel model, const RadvEnvOverrides& overrides) {
  if (model == XclipseModel::kNone) {
    return {};
  }
  const XclipseChipProfile& chip = GetXclipseProfile(model);
  std::vector<std::pair<std::string, std::string>> env;
  env.reserve(8);

  // Samsung's vendor gralloc tiled buffers read back black under RADV without linear gralloc.
  env.emplace_back("MESA_GRALLOC_LINEAR", "1");

  const int pbb = ResolveKnob(overrides.pbb, chip.default_pbb);
  env.emplace_back("RADV_XCLIPSE_PBB", pbb ? "1" : "0");

  const int dcc = ResolveKnob(overrides.dcc, chip.default_dcc);
  env.emplace_back("RADV_XCLIPSE_DCC", dcc ? "1" : "0");

  env.emplace_back("RADV_XCLIPSE_DBFLUSH", chip.needs_full_db_flush ? "1" : "0");
  if (chip.needs_nopf) {
    env.emplace_back("RADV_XCLIPSE_NOPF", "1");
  }
  if (chip.needs_llc_policy) {
    env.emplace_back("RADV_XCLIPSE_LLC", "1");
  }
  if (overrides.nggc == 1) {
    env.emplace_back("RADV_PERFTEST", "nggc");
  }
  if (overrides.perf_log > 0) {
    env.emplace_back("RADV_XCLIPSE_PERF", "1");
  }
  return env;
}

void ApplyXclipseDriverEnvironment(XclipseModel model, const RadvEnvOverrides& overrides) {
  const auto entries = BuildRadvEnvEntries(model, overrides);
  for (const auto& [key, val] : entries) {
    setenv(key.c_str(), val.c_str(), 1);
  }
#if defined(__ANDROID__)
  const XclipseChipProfile& chip = GetXclipseProfile(model);
  __android_log_print(ANDROID_LOG_INFO, "XclipseHAL",
                      "Applied RADV env for %s (%s, %u CU, env_count=%zu)",
                      chip.name, chip.codename, chip.compute_units, entries.size());
#endif
}

}  // namespace xclipse_hal
