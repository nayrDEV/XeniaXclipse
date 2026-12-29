/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2026 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#ifndef XENIA_CPU_BACKEND_A64_SPIN_BACKOFF_PARK_LOGIC_H_
#define XENIA_CPU_BACKEND_A64_SPIN_BACKOFF_PARK_LOGIC_H_

#include <cstdint>

namespace xe {
namespace cpu {
namespace backend {
namespace a64 {

// Pure per-thread adaptive spin-then-park state machine for OPCODE_SPIN_BACKOFF
// under host-OS threading (guest_scheduler = false).
//
// Why site_id + post-call gap matters:
// A thread submitting thousands of draw calls per frame (e.g. UE3's 5,600
// draws/frame) can execute isolated 1-iteration spin-backoffs every 30-150 us
// while doing real work in between. Measuring a wide 200 us gap from entry time
// mistakes those independent checks for one continuous spin and inserts
// repeated 30 us NanoSleeps into active CPU work.
//
// Instead, an episode continues ONLY when:
//   1. The call comes from the exact same guest function (`site_id`), AND
//   2. The elapsed time since the previous call *returned* (`last_end_ns`) is
//      <= kGapNs (20 us — real tight spin loops re-enter in < 5 us, even right
//      after waking from NanoSleep).
//
// Once a real continuous spin crosses kSpinIters uninterrupted iterations, it
// sleeps in bounded slices (30 us, escalating to 100 us after kEscalateIters)
// so idle/GPU-waiting threads release their big core and prevent thermal
// throttling without adding latency to short locks or frame pacing.
struct SpinBackoffParkState {
  static constexpr uint32_t kSpinIters = 24;
  static constexpr uint32_t kEscalateIters = 40;
  static constexpr int64_t kShortParkNs = 30000;   // 30 us initial bounded park
  static constexpr int64_t kLongParkNs = 100000;   // 100 us sustained wait park
  static constexpr int64_t kGapNs = 20000;         // >20 us real work -> reset

  struct Decision {
    int64_t sleep_ns = 0;       // 0 => cheap inline spin (isb sy), >0 => sleep
    bool episode_ended = false;
    int64_t ended_episode_ns = 0;
  };

  uint64_t last_site_id = 0;
  uint32_t consec = 0;
  int64_t last_end_ns = 0;
  int64_t ep_start_ns = 0;

  Decision Step(uint64_t site_id, int64_t now_ns) {
    Decision d;
    const bool new_site = (last_end_ns != 0 && site_id != last_site_id);
    const bool gap_exceeded =
        (last_end_ns == 0 || (now_ns - last_end_ns) > kGapNs);
    if (new_site || gap_exceeded) {
      if (last_end_ns != 0) {
        d.episode_ended = true;
        d.ended_episode_ns = last_end_ns - ep_start_ns;
      }
      consec = 0;
      ep_start_ns = now_ns;
      last_site_id = site_id;
    }
    last_end_ns = now_ns;
    if (++consec < kSpinIters) {
      d.sleep_ns = 0;
      return d;
    }
    d.sleep_ns = (consec >= kEscalateIters) ? kLongParkNs : kShortParkNs;
    return d;
  }

  // Must be called immediately after NanoSleep returns so timer slack during
  // sleep is not miscounted as "real work between iterations".
  void RecordWake(int64_t wake_now_ns) { last_end_ns = wake_now_ns; }
};

}  // namespace a64
}  // namespace backend
}  // namespace cpu
}  // namespace xe

#endif  // XENIA_CPU_BACKEND_A64_SPIN_BACKOFF_PARK_LOGIC_H_
