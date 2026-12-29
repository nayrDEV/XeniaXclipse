#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

cat <<'EOF' > "$TMP/test_spin_backoff_park.cc"
#include <cassert>
#include <cstdint>
#include <cstdio>

#include "xenia/cpu/backend/a64/spin_backoff_park_logic.h"

using xe::cpu::backend::a64::SpinBackoffParkState;

int main() {
  // 1. Periodic short spins (e.g., 5,000 UE3 draw calls with 50 us between
  //    isolated checks) must NEVER sleep.
  {
    SpinBackoffParkState s;
    int64_t t = 1'000'000;
    for (int i = 0; i < 5000; ++i) {
      auto d = s.Step(0x82C25CC0u, t);
      assert(d.sleep_ns == 0);
      t += 50'000;  // 50 us of real work (> 20 us kGapNs)
    }
  }

  // 2. Switching site_id across different guest functions within 5 us must
  //    reset the streak and NEVER sleep.
  {
    SpinBackoffParkState s;
    int64_t t = 1'000'000;
    for (int i = 0; i < 100; ++i) {
      uint64_t site = (i & 1) ? 0x82C25CC0u : 0x82F2A498u;
      auto d = s.Step(site, t);
      assert(d.sleep_ns == 0);
      t += 5'000;  // 5 us
    }
  }

  // 3. A real continuous spin loop (same site_id, 2 us apart) spins cheaply
  //    for kSpinIters - 1 iterations, parks at 30 us, escalates to 100 us at
  //    kEscalateIters, survives Android timer slack (180 us actual wake) via
  //    RecordWake(), and immediately resets once >20 us of real work runs.
  {
    SpinBackoffParkState s;
    int64_t t = 1'000'000;
    for (uint32_t i = 1; i < SpinBackoffParkState::kSpinIters; ++i) {
      auto d = s.Step(0x82C25CC0u, t);
      assert(d.sleep_ns == 0);
      t += 2'000;  // 2 us per tight spin
    }
    for (uint32_t i = SpinBackoffParkState::kSpinIters;
         i < SpinBackoffParkState::kEscalateIters; ++i) {
      auto d = s.Step(0x82C25CC0u, t);
      assert(d.sleep_ns == SpinBackoffParkState::kShortParkNs);
      // Simulate Android timer slack (woke 180 us later), then 3 us to re-enter
      t += 180'000;
      s.RecordWake(t);
      t += 3'000;
    }
    // Escalated sustained park: 100 us
    for (int i = 0; i < 10; ++i) {
      auto d = s.Step(0x82C25CC0u, t);
      assert(d.sleep_ns == SpinBackoffParkState::kLongParkNs);
      t += 250'000;
      s.RecordWake(t);
      t += 3'000;
    }
    // Exit loop and do 35 us of real work -> next episode starts fresh!
    t += 35'000;
    auto d = s.Step(0x82C25CC0u, t);
    assert(d.episode_ended);
    assert(d.ended_episode_ns > 0);
    assert(d.sleep_ns == 0);
  }

  std::printf("ALL SpinBackoffParkState TESTS PASSED!\n");
  return 0;
}
EOF

c++ -std=c++20 -Wall -Wextra -Werror -fsanitize=address,undefined \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP/test_spin_backoff_park.cc" -o "$TMP/test_spin_backoff_park"
"$TMP/test_spin_backoff_park"
