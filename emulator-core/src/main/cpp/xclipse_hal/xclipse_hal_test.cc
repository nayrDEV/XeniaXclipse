// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#include "xclipse_cpu_affinity.h"
#include "xclipse_profile.h"

#include <algorithm>
#include <cassert>
#include <cstdio>

namespace {

std::string FindEnv(const std::vector<std::pair<std::string, std::string>>& env,
                    const std::string& key) {
  for (const auto& [k, v] : env) {
    if (k == key) {
      return v;
    }
  }
  return {};
}

void TestSocDetection() {
  using xclipse_hal::DetectXclipseModelFromSoc;
  using xclipse_hal::XclipseModel;
  assert(DetectXclipseModelFromSoc("s5e8845") == XclipseModel::k530);
  assert(DetectXclipseModelFromSoc("S5E8855") == XclipseModel::k540);
  assert(DetectXclipseModelFromSoc("s5e8865") == XclipseModel::k550);
  assert(DetectXclipseModelFromSoc("s5e9925") == XclipseModel::k920);
  assert(DetectXclipseModelFromSoc("s5e9935") == XclipseModel::k920);
  assert(DetectXclipseModelFromSoc("s5e9945") == XclipseModel::k940);
  assert(DetectXclipseModelFromSoc("s5e9955") == XclipseModel::k950);
  assert(DetectXclipseModelFromSoc("s5e9965") == XclipseModel::k960);
  assert(DetectXclipseModelFromSoc("SM8650") == XclipseModel::kNone);
  assert(DetectXclipseModelFromSoc("") == XclipseModel::kNone);
}

void TestGpuNameDetection() {
  using xclipse_hal::DetectXclipseModelFromGpuName;
  using xclipse_hal::XclipseModel;
  assert(DetectXclipseModelFromGpuName("Samsung Xclipse 530") == XclipseModel::k530);
  assert(DetectXclipseModelFromGpuName("AMD Radeon Graphics (RADV TITAN)") == XclipseModel::k530);
  assert(DetectXclipseModelFromGpuName("Samsung Xclipse 940") == XclipseModel::k940);
  assert(DetectXclipseModelFromGpuName("Adreno (TM) 740") == XclipseModel::kNone);
}

void TestRadvEnvBuilder() {
  using xclipse_hal::BuildRadvEnvEntries;
  using xclipse_hal::RadvEnvOverrides;
  using xclipse_hal::XclipseModel;

  assert(BuildRadvEnvEntries(XclipseModel::kNone, {}).empty());

  // Xclipse 530 defaults: PBB=1, DCC=1, DBFLUSH=1, NOPF absent, GRALLOC_LINEAR=1.
  auto e530 = BuildRadvEnvEntries(XclipseModel::k530, {});
  assert(FindEnv(e530, "MESA_GRALLOC_LINEAR") == "1");
  assert(FindEnv(e530, "RADV_XCLIPSE_PBB") == "1");
  assert(FindEnv(e530, "RADV_XCLIPSE_DCC") == "1");
  assert(FindEnv(e530, "RADV_XCLIPSE_DBFLUSH") == "1");
  assert(FindEnv(e530, "RADV_XCLIPSE_NOPF").empty());

  // Default: RADV_PERFTEST=nggc omitted.
  assert(FindEnv(e530, "RADV_PERFTEST").empty());

  // Explicit overrides for 530 (including disabling PBB and forcing NGGC/PERF).
  auto e530_ov = BuildRadvEnvEntries(
      XclipseModel::k530, RadvEnvOverrides{.pbb = 0, .dcc = 0, .nggc = 1, .perf_log = 1});
  assert(FindEnv(e530_ov, "RADV_XCLIPSE_PBB") == "0");
  assert(FindEnv(e530_ov, "RADV_XCLIPSE_DCC") == "0");
  assert(FindEnv(e530_ov, "RADV_PERFTEST") == "nggc");
  assert(FindEnv(e530_ov, "RADV_XCLIPSE_PERF") == "1");

  // Xclipse 950 enables PBB by default; Xclipse 960 disables it.
  assert(FindEnv(BuildRadvEnvEntries(XclipseModel::k950, {}), "RADV_XCLIPSE_PBB") == "1");
  assert(FindEnv(BuildRadvEnvEntries(XclipseModel::k960, {}), "RADV_XCLIPSE_PBB") == "0");

  // Explicit NGGC off keeps RADV_PERFTEST omitted.
  auto e530_nggc_off = BuildRadvEnvEntries(XclipseModel::k530, RadvEnvOverrides{.nggc = 0});
  assert(FindEnv(e530_nggc_off, "RADV_PERFTEST").empty());

  // Xclipse 940 & 960 quirks.
  auto e940 = BuildRadvEnvEntries(XclipseModel::k940, {});
  assert(FindEnv(e940, "RADV_XCLIPSE_NOPF") == "1");
  assert(FindEnv(e940, "RADV_XCLIPSE_DBFLUSH") == "0");
  auto e960 = BuildRadvEnvEntries(XclipseModel::k960, {});
  assert(FindEnv(e960, "RADV_XCLIPSE_LLC") == "1");
}

void TestCpuPartitioning() {
  using xclipse_hal::PartitionCpuClusters;

  // Exynos 1480 (Galaxy A55): 4x A55 (2050MHz) + 4x A78 (2750MHz).
  auto a55 = PartitionCpuClusters({2050000, 2050000, 2050000, 2050000, 2750000, 2750000, 2750000, 2750000});
  assert((a55.little_cores == std::vector<int>{0, 1, 2, 3}));
  assert((a55.big_prime_cores == std::vector<int>{4, 5, 6, 7}));

  // Exynos 2400 (S24): 4x A520 + 3x A720 + 2x A720 + 1x X4.
  auto s24 = PartitionCpuClusters({1950000, 1950000, 1950000, 1950000,
                                   2600000, 2600000, 2600000,
                                   2900000, 2900000, 3210000});
  assert((s24.little_cores == std::vector<int>{0, 1, 2, 3}));
  assert((s24.big_prime_cores == std::vector<int>{4, 5, 6, 7, 8, 9}));

  // Homogeneous fallback.
  auto uni = PartitionCpuClusters({2000000, 2000000});
  assert(uni.little_cores.empty());
  assert((uni.big_prime_cores == std::vector<int>{0, 1}));

  // Guest CPU big-core policy: >= 4 big cores pins all guest CPUs 0..5.
  using xclipse_hal::ShouldPinGuestCpuToBigCores;
  for (int cpu = 0; cpu < 6; ++cpu) {
    assert(ShouldPinGuestCpuToBigCores(cpu, a55));
    assert(ShouldPinGuestCpuToBigCores(cpu, s24));
  }
  // Fewer than 4 big cores pins only CPUs 0..1 to avoid oversubscription.
  auto small_big = PartitionCpuClusters({1800000, 1800000, 1800000, 1800000, 2400000, 2400000});
  assert(ShouldPinGuestCpuToBigCores(0, small_big));
  assert(ShouldPinGuestCpuToBigCores(1, small_big));
  assert(!ShouldPinGuestCpuToBigCores(2, small_big));
  assert(!ShouldPinGuestCpuToBigCores(5, small_big));
  assert(!ShouldPinGuestCpuToBigCores(-1, a55));
  // Explicit little_cpu_mask routes selected auxiliary CPUs (e.g. 4 & 5 = 0x30)
  // to Little cores while preserving Big-core pinning for CPUs 0..3.
  assert(ShouldPinGuestCpuToBigCores(0, a55, 0x30u));
  assert(ShouldPinGuestCpuToBigCores(3, a55, 0x30u));
  assert(!ShouldPinGuestCpuToBigCores(4, a55, 0x30u));
  assert(!ShouldPinGuestCpuToBigCores(5, a55, 0x30u));
}

}  // namespace

int main() {
  TestSocDetection();
  TestGpuNameDetection();
  TestRadvEnvBuilder();
  TestCpuPartitioning();
  std::printf("xclipse_hal_test: ALL PASSED\n");
  return 0;
}
