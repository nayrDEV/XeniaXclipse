#!/usr/bin/env bash
# Opens the Xclipse TUI in a small terminal window (Alacritty or Konsole).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TUI="$ROOT/tools/xclipse-tui.sh"
TITLE="Xclipse Monitor"

if command -v alacritty >/dev/null 2>&1; then
  exec alacritty --title "$TITLE" --class xclipse-monitor \
    --option window.dimensions.columns=92 \
    --option window.dimensions.lines=30 \
    -e "$TUI" "$@"
fi
if command -v konsole >/dev/null 2>&1; then
  exec konsole --title "$TITLE" --geometry 92x30 -e "$TUI" "$@"
fi
echo "Nenhum terminal gráfico encontrado (alacritty/konsole)." >&2
exit 1
