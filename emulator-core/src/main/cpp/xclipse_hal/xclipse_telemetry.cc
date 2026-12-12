// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#include "xclipse_telemetry.h"

#include <cmath>
#include <fstream>
#include <string>

namespace xclipse_hal {
namespace {

int32_t ReadIntSysfs(const char* path) {
  std::ifstream file(path);
  if (!file.is_open()) {
    return -1;
  }
  int64_t val = -1;
  file >> val;
  return file.fail() ? -1 : static_cast<int32_t>(val);
}

int32_t ReadTempMilliC(const char* path) {
  std::ifstream file(path);
  if (!file.is_open()) {
    return -1;
  }
  double temp_c = -1.0;
  file >> temp_c;
  if (file.fail() || temp_c < 0.0) {
    return -1;
  }
  // Exynos gpu_tmu reports either degrees Celsius (e.g. "42.0") or millidegrees ("42000").
  return temp_c > 200.0 ? static_cast<int32_t>(std::lround(temp_c))
                        : static_cast<int32_t>(std::lround(temp_c * 1000.0));
}

}  // namespace

XclipseGpuSnapshot ReadXclipseGpuSnapshot() {
  return XclipseGpuSnapshot{
      .busy_pct = ReadIntSysfs("/sys/kernel/gpu/gpu_busy"),
      .clock_khz = ReadIntSysfs("/sys/kernel/gpu/gpu_clock"),
      .max_clock_khz = ReadIntSysfs("/sys/kernel/gpu/gpu_max_clock"),
      .temp_millic = ReadTempMilliC("/sys/kernel/gpu/gpu_tmu"),
  };
}

}  // namespace xclipse_hal
