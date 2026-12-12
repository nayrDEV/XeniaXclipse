// Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause

#ifndef XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_TELEMETRY_H_
#define XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_TELEMETRY_H_

#include <cstdint>

namespace xclipse_hal {

struct XclipseGpuSnapshot {
  int32_t busy_pct = -1;
  int32_t clock_khz = -1;
  int32_t max_clock_khz = -1;
  int32_t temp_millic = -1;
};

// Reads Samsung Exynos /sys/kernel/gpu/* nodes safely (returns -1 for unreadable fields).
XclipseGpuSnapshot ReadXclipseGpuSnapshot();

}  // namespace xclipse_hal

#endif  // XENIAXCLIPSE_XCLIPSE_HAL_XCLIPSE_TELEMETRY_H_
