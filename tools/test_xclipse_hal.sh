#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
HAL="$ROOT/emulator-core/src/main/cpp/xclipse_hal"
OUT="/tmp/xclipse_hal_test"
clang++ -std=c++20 -O2 -Wall -Wextra -Werror \
  -I"$HAL" \
  "$HAL/xclipse_profile.cc" \
  "$HAL/xclipse_cpu_affinity.cc" \
  "$HAL/xclipse_hal_test.cc" \
  -lpthread -o "$OUT"
"$OUT"
rm -f "$OUT"
