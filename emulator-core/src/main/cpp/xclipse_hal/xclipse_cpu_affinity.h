// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#ifndef XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_CPU_AFFINITY_H_
#define XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_CPU_AFFINITY_H_

#include <cstdint>
#include <vector>

namespace xclipse_hal {

struct CpuClusterLayout {
  std::vector<int> little_cores;
  std::vector<int> big_prime_cores;
};

// Pure cluster partitioner (host-testable): splits asymmetric ARM big.LITTLE /
// DynamIQ cores by max frequency so hot threads run on Big/Prime cores and
// background shader compilation runs on Little cores.
CpuClusterLayout PartitionCpuClusters(const std::vector<uint32_t>& max_freqs_khz);

// Reads /sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq once and caches it.
const CpuClusterLayout& GetCpuClusterLayout();

// Pure policy (host-testable): decides whether a GuestScheduler CPU dispatch
// thread should be pinned to Big/Prime cores. On Exynos SoCs with >= 4
// Big/Prime cores (e.g. Exynos 1480 4xA78, Exynos 2200/2400/2500), pinning all
// 6 guest CPUs prevents games whose main thread runs on Guest CPU 2..5 (such
// as NFS Most Wanted on CPU 2) from being stranded on in-order A55 little cores.
// Any CPU index set in little_cpu_mask (bit i == 1) is explicitly routed to
// Little cores instead (e.g. spinning auxiliary worker CPUs 4 & 5 in Glacier
// Engine, freeing two Big cores and cutting power without altering guest timing).
bool ShouldPinGuestCpuToBigCores(int cpu_index, const CpuClusterLayout& layout,
                                 uint32_t little_cpu_mask = 0);

bool PinCurrentThreadToBigCores();
bool PinCurrentThreadToLittleCores();

// Lightweight RAII wrapper over Android APerformanceHintManager (API 31+)
// loaded dynamically from libandroid.so. Safe no-op on API < 31.
class XclipseAdpfSession {
 public:
  XclipseAdpfSession() = default;
  ~XclipseAdpfSession();

  XclipseAdpfSession(const XclipseAdpfSession&) = delete;
  XclipseAdpfSession& operator=(const XclipseAdpfSession&) = delete;

  bool Open(const std::vector<int32_t>& tids, int64_t target_duration_ns);
  void ReportActualDuration(int64_t actual_duration_ns);
  void UpdateTargetDuration(int64_t target_duration_ns);
  void Close();

 private:
  void* lib_ = nullptr;
  void* session_ = nullptr;
  void (*close_fn_)(void*) = nullptr;
  int (*report_fn_)(void*, int64_t) = nullptr;
  int (*update_target_fn_)(void*, int64_t) = nullptr;
};

}  // namespace xclipse_hal

#endif  // XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_CPU_AFFINITY_H_
