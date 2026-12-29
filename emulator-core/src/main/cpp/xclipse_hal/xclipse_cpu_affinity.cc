// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#include "xclipse_cpu_affinity.h"

#include <algorithm>
#include <dlfcn.h>
#include <fstream>
#include <pthread.h>
#include <sched.h>
#include <string>

#if defined(__ANDROID__)
#include <unistd.h>
#endif

namespace xclipse_hal {
namespace {

std::vector<uint32_t> ProbeHostCoreMaxFreqsKhz() {
  std::vector<uint32_t> freqs;
  for (int cpu = 0; cpu < 32; ++cpu) {
    const std::string path =
        "/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq";
    std::ifstream file(path);
    if (!file.is_open()) {
      break;
    }
    uint32_t khz = 0;
    file >> khz;
    freqs.push_back(khz);
  }
  return freqs;
}

bool ApplyAffinityList(const std::vector<int>& cores) {
  if (cores.empty()) {
    return false;
  }
  cpu_set_t set;
  CPU_ZERO(&set);
  for (int cpu : cores) {
    if (cpu >= 0 && cpu < CPU_SETSIZE) {
      CPU_SET(cpu, &set);
    }
  }
#if defined(__ANDROID__)
  return sched_setaffinity(gettid(), sizeof(set), &set) == 0;
#elif defined(__linux__)
  return pthread_setaffinity_np(pthread_self(), sizeof(set), &set) == 0;
#else
  return false;
#endif
}

}  // namespace

CpuClusterLayout PartitionCpuClusters(const std::vector<uint32_t>& max_freqs_khz) {
  CpuClusterLayout layout;
  if (max_freqs_khz.empty()) {
    return layout;
  }
  const auto [min_it, max_it] = std::minmax_element(max_freqs_khz.begin(), max_freqs_khz.end());
  const uint32_t min_freq = *min_it;
  const uint32_t max_freq = *max_it;
  if (min_freq == max_freq) {
    for (size_t i = 0; i < max_freqs_khz.size(); ++i) {
      layout.big_prime_cores.push_back(static_cast<int>(i));
    }
    return layout;
  }
  // Cores strictly above the minimum cluster frequency belong to Big/Prime clusters.
  for (size_t i = 0; i < max_freqs_khz.size(); ++i) {
    if (max_freqs_khz[i] > min_freq) {
      layout.big_prime_cores.push_back(static_cast<int>(i));
    } else {
      layout.little_cores.push_back(static_cast<int>(i));
    }
  }
  return layout;
}

const CpuClusterLayout& GetCpuClusterLayout() {
  static const CpuClusterLayout layout = PartitionCpuClusters(ProbeHostCoreMaxFreqsKhz());
  return layout;
}

bool ShouldPinGuestCpuToBigCores(int cpu_index, const CpuClusterLayout& layout,
                                 uint32_t little_cpu_mask) {
  if (cpu_index < 0 || layout.big_prime_cores.empty()) {
    return false;
  }
  if (cpu_index < 32 && (little_cpu_mask & (1u << cpu_index)) != 0) {
    return false;
  }
  if (layout.big_prime_cores.size() >= 4) {
    return true;
  }
  return cpu_index <= 1;
}

bool PinCurrentThreadToBigCores() {
  return ApplyAffinityList(GetCpuClusterLayout().big_prime_cores);
}

bool PinCurrentThreadToLittleCores() {
  return ApplyAffinityList(GetCpuClusterLayout().little_cores);
}

XclipseAdpfSession::~XclipseAdpfSession() { Close(); }

bool XclipseAdpfSession::Open(const std::vector<int32_t>& tids, int64_t target_duration_ns) {
  Close();
  if (tids.empty() || target_duration_ns <= 0) {
    return false;
  }
#if !defined(__ANDROID__)
  return false;
#else
  lib_ = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
  if (!lib_) {
    return false;
  }
  using GetManagerFn = void* (*)();
  using CreateSessionFn = void* (*)(void*, const int32_t*, size_t, int64_t);
  auto get_mgr = reinterpret_cast<GetManagerFn>(dlsym(lib_, "APerformanceHint_getManager"));
  auto create_fn = reinterpret_cast<CreateSessionFn>(dlsym(lib_, "APerformanceHint_createSession"));
  close_fn_ = reinterpret_cast<void (*)(void*)>(dlsym(lib_, "APerformanceHint_closeSession"));
  report_fn_ = reinterpret_cast<int (*)(void*, int64_t)>(
      dlsym(lib_, "APerformanceHint_reportActualWorkDuration"));
  update_target_fn_ = reinterpret_cast<int (*)(void*, int64_t)>(
      dlsym(lib_, "APerformanceHint_updateTargetWorkDuration"));
  if (!get_mgr || !create_fn || !close_fn_) {
    Close();
    return false;
  }
  void* mgr = get_mgr();
  if (!mgr) {
    Close();
    return false;
  }
  session_ = create_fn(mgr, tids.data(), tids.size(), target_duration_ns);
  if (!session_) {
    Close();
    return false;
  }
  return true;
#endif
}

void XclipseAdpfSession::ReportActualDuration(int64_t actual_duration_ns) {
  if (session_ && report_fn_ && actual_duration_ns > 0) {
    report_fn_(session_, actual_duration_ns);
  }
}

void XclipseAdpfSession::UpdateTargetDuration(int64_t target_duration_ns) {
  if (session_ && update_target_fn_ && target_duration_ns > 0) {
    update_target_fn_(session_, target_duration_ns);
  }
}

void XclipseAdpfSession::Close() {
  if (session_ && close_fn_) {
    close_fn_(session_);
  }
  session_ = nullptr;
  close_fn_ = nullptr;
  report_fn_ = nullptr;
  update_target_fn_ = nullptr;
  if (lib_) {
    dlclose(lib_);
    lib_ = nullptr;
  }
}

}  // namespace xclipse_hal
