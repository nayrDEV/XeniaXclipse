#!/usr/bin/env bash
# Runs the Xclipse TUI in the current terminal and always restores it.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cleanup() {
  stty sane 2>/dev/null || true
  printf '\033[?25h\033[0m' 2>/dev/null || true
}
trap cleanup EXIT INT TERM
cd "$ROOT"
./tools/xclipse.lua tui "$@"
