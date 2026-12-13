#!/usr/bin/env python3
"""Agile ADB game controller & live GPU profiler for XeniaXclipse.

Fast single-session input bursts, instant screencap, live GPU/FPS sampling,
and windowed xe.log breakdown analysis for any Xbox 360 game on Galaxy A55.

Examples:
  tools/padctl.py launch "/sdcard/game/XBOX 360/The_Sims_TM_3/default.xex" --breakdown
  tools/padctl.py send A w1.0 DN DN A w2.0 shot:bench/sims3/menu.png
  tools/padctl.py shot bench/sims3/now.png
  tools/padctl.py sample 10 --out bench/sims3_menu_bd
  tools/padctl.py stop
"""
import argparse
import os
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ADB = "/home/nayorauraxx/Android/Sdk/platform-tools/adb"
SERIAL = os.environ.get("XCLIPSE_SERIAL", "RXCXB05B1FZ")
PKG = "com.xeniaxclipse.emu"
STORAGE = f"/storage/emulated/0/Android/data/{PKG}/files/compose"
REMOTE_LOG = f"{STORAGE}/xe.log"
DEFAULT_RADV = "/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip"

# Short ergonomic aliases -> Xenia pad_live tokens
ALIASES = {
    "ST": "START",
    "BK": "BACK",
    "UP": "DPAD_UP",
    "DN": "DPAD_DOWN",
    "DOWN": "DPAD_DOWN",
    "LF": "DPAD_LEFT",
    "LEFT": "DPAD_LEFT",
    "RG": "DPAD_RIGHT",
    "RIGHT": "DPAD_RIGHT",
    "L1": "LB",
    "R1": "RB",
    "L2": "LT",
    "R2": "RT",
}


def adb(*args, binary=False):
    cmd = [ADB, "-s", SERIAL, *args]
    return subprocess.run(cmd, capture_output=True, text=not binary)


def adb_sh(shell_cmd: str) -> str:
    return adb("shell", shell_cmd).stdout.strip()


def get_telemetry_line() -> str:
    cmd = (
        "busy=$(cat /sys/kernel/gpu/gpu_busy 2>/dev/null || echo -); "
        "clk=$(cat /sys/kernel/gpu/gpu_clock 2>/dev/null || echo 0); "
        "max=$(cat /sys/kernel/gpu/gpu_max_clock 2>/dev/null || echo 0); "
        "tmp=$(cat /sys/kernel/gpu/gpu_tmu 2>/dev/null || echo 0); "
        f"frm=$(grep -aoE 'f:[0-9]+' '{REMOTE_LOG}' 2>/dev/null | tail -n 1); "
        "echo \"$busy|$clk|$max|$tmp|$frm\""
    )
    raw = adb_sh(cmd)
    parts = raw.split("|")
    if len(parts) < 5:
        return raw
    busy, clk, maxc, tmp, frm = parts[:5]
    try:
        clk_m = int(clk) // 1000
        max_m = int(maxc) // 1000
    except ValueError:
        clk_m, max_m = 0, 0
    try:
        temp_c = float(tmp) / 1000.0 if float(tmp) > 200 else float(tmp)
    except ValueError:
        temp_c = 0.0
    return f"{frm or 'f:?'} | gpu={busy}% @{clk_m}/{max_m}MHz | temp={temp_c:.1f}C"


def get_current_frame() -> int:
    out = adb_sh(f"grep -aoE 'f:[0-9]+' '{REMOTE_LOG}' 2>/dev/null | tail -n 1")
    m = re.search(r"f:([0-9]+)", out)
    return int(m.group(1)) if m else 0


def take_shot(out_path: str) -> Path:
    p = Path(out_path)
    if not p.is_absolute():
        p = ROOT / p
    p.parent.mkdir(parents=True, exist_ok=True)
    r = adb("exec-out", "screencap", "-p", binary=True)
    if r.returncode != 0 or len(r.stdout) < 1000:
        raise RuntimeError(f"screencap failed ({r.returncode}, {len(r.stdout)}B)")
    p.write_bytes(r.stdout)
    return p


def normalize_pad_token(tok: str) -> tuple[str, int]:
    """Convert shorthand like 'DN:200' or 'A' or 'LY=-1000:1200' -> (spec, hold_ms)."""
    hold_ms = 120
    if ":" in tok:
        left, right = tok.rsplit(":", 1)
        if right.isdigit():
            hold_ms = int(right)
            tok = left
    parts = []
    for part in tok.split("+"):
        up = part.upper()
        parts.append(ALIASES.get(up, up) if "=" not in part else part.upper())
    return "+".join(parts), hold_ms


def send_sequence(tokens: list[str]):
    """Execute button/axis/wait/shot steps using batched ADB shell commands."""
    shell_lines = []
    nonce_base = int(time.time() * 1000) % 1000000

    def flush_shell():
        if not shell_lines:
            return
        adb_sh("; ".join(shell_lines))
        shell_lines.clear()

    idx = 0
    for tok in tokens:
        if tok.startswith("shot:"):
            flush_shell()
            path = tok[5:]
            p = take_shot(path)
            print(f"[shot] {p} | {get_telemetry_line()}", flush=True)
        elif tok == "gpu" or tok == "status":
            flush_shell()
            print(f"[stat] {get_telemetry_line()}", flush=True)
        elif re.fullmatch(r"w[0-9]+(\.[0-9]+)?", tok):
            sec = float(tok[1:])
            shell_lines.append(f"sleep {sec:.3f}")
        elif re.fullmatch(r"[0-9]+x.+", tok):
            # Repeat shorthand e.g. 3xDN
            count_s, inner = tok.split("x", 1)
            spec, hold_ms = normalize_pad_token(inner)
            for _ in range(int(count_s)):
                nonce = nonce_base + idx
                idx += 1
                shell_lines.append(
                    f"setprop debug.xendroid.pad '{spec}:{hold_ms}#{nonce}'"
                )
                wait_s = max(0.28, (hold_ms + 160) / 1000.0)
                shell_lines.append(f"sleep {wait_s:.3f}")
        else:
            spec, hold_ms = normalize_pad_token(tok)
            nonce = nonce_base + idx
            idx += 1
            shell_lines.append(
                f"setprop debug.xendroid.pad '{spec}:{hold_ms}#{nonce}'"
            )
            wait_s = max(0.25, (hold_ms + 140) / 1000.0)
            shell_lines.append(f"sleep {wait_s:.3f}")

    flush_shell()
    print(f"[done] {get_telemetry_line()}", flush=True)


def cmd_launch(args):
    subprocess.run(["lua", "tools/xclipse.lua", "stop"], cwd=ROOT)
    subprocess.run(["lua", "tools/xclipse.lua", "clearprops"], cwd=ROOT)
    bd = "true" if args.breakdown else "false"
    subprocess.run(
        ["lua", "tools/xclipse.lua", "cfg", "set", "GPU.render_scale_075x=false"],
        cwd=ROOT, check=True,
    )
    subprocess.run(
        ["lua", "tools/xclipse.lua", "cfg", "set", f"GPU.log_gpu_frame_time_breakdown={bd}"],
        cwd=ROOT, check=True,
    )
    subprocess.run(
        ["lua", "tools/xclipse.lua", "cfg", "set", f"Vulkan.log_gpu_frame_time_breakdown_passes={bd}"],
        cwd=ROOT, check=True,
    )
    adb_sh(f"rm -f '{REMOTE_LOG}'")
    for p in args.prop:
        k, v = p.split("=", 1)
        if not k.startswith("debug."):
            k = "debug.xendroid." + k
        adb_sh(f"setprop {k} '{v}'")

    r = subprocess.run(
        ["lua", "tools/xclipse.lua", "run", "--game", args.game, "--driver", args.driver],
        cwd=ROOT, capture_output=True, text=True,
    )
    if r.returncode != 0:
        print(r.stdout, r.stderr, file=sys.stderr)
        sys.exit(r.returncode)
    print(f"[launch] {args.game} (breakdown={bd})", flush=True)

    if args.wait_frame > 0:
        t0 = time.time()
        while time.time() - t0 < args.timeout:
            f = get_current_frame()
            if f >= args.wait_frame:
                print(f"[ready] reached f:{f} in {time.time() - t0:.1f}s", flush=True)
                break
            time.sleep(1.0)
    adb_sh("cmd statusbar collapse")
    if args.shot:
        p = take_shot(args.shot)
        print(f"[shot] {p} | {get_telemetry_line()}", flush=True)
    else:
        print(f"[stat] {get_telemetry_line()}", flush=True)


def cmd_sample(args):
    out_dir = Path(args.out) if args.out else ROOT / "bench" / f"{time.strftime('%Y%m%d_%H%M%S')}_sample"
    if not out_dir.is_absolute():
        out_dir = ROOT / out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    f0 = get_current_frame()
    t0 = time.time()
    take_shot(str(out_dir / "before.png"))
    gpu_res = subprocess.run(
        ["lua", "tools/xclipse.lua", "gpu", "--seconds", str(args.seconds)],
        cwd=ROOT, capture_output=True, text=True,
    )
    dt = time.time() - t0
    f1 = get_current_frame()
    take_shot(str(out_dir / "after.png"))

    (out_dir / "gpu.txt").write_text(gpu_res.stdout)
    log_path = out_dir / "xe.log"
    adb("pull", REMOTE_LOG, str(log_path))

    fps = (f1 - f0) / max(dt, 0.1)
    print(f"=== Sample {out_dir.name}: f:{f0}..{f1} (+{f1-f0} in {dt:.1f}s -> {fps:.2f} FPS) ===")
    print(gpu_res.stdout.strip())

    if f1 > f0 + 3:
        ares = subprocess.run(
            ["lua", "tools/xclipse.lua", "analyze", str(log_path),
             "--from-frame", str(f0), "--to-frame", str(f1)],
            cwd=ROOT, capture_output=True, text=True,
        )
        (out_dir / "analyze.txt").write_text(ares.stdout)
        print("\n--- BREAKDOWN ---")
        print(ares.stdout.strip())


def cmd_stop(_args):
    subprocess.run(["lua", "tools/xclipse.lua", "stop"], cwd=ROOT)
    subprocess.run(["lua", "tools/xclipse.lua", "clearprops"], cwd=ROOT)
    subprocess.run(["lua", "tools/xclipse.lua", "cfg", "set", "GPU.log_gpu_frame_time_breakdown=false"], cwd=ROOT)
    subprocess.run(["lua", "tools/xclipse.lua", "cfg", "set", "Vulkan.log_gpu_frame_time_breakdown_passes=false"], cwd=ROOT)
    subprocess.run(["lua", "tools/xclipse.lua", "status"], cwd=ROOT)


def main():
    ap = argparse.ArgumentParser(description="Agile ADB controller + profiler for XeniaXclipse")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_launch = sub.add_parser("launch")
    p_launch.add_argument("game")
    p_launch.add_argument("--driver", default=DEFAULT_RADV)
    p_launch.add_argument("--breakdown", action="store_true")
    p_launch.add_argument("--wait-frame", type=int, default=60)
    p_launch.add_argument("--timeout", type=int, default=90)
    p_launch.add_argument("--shot", default=None)
    p_launch.add_argument("--prop", action="append", default=[])
    p_launch.set_defaults(func=cmd_launch)

    p_send = sub.add_parser("send")
    p_send.add_argument("tokens", nargs="+")
    p_send.set_defaults(func=lambda a: send_sequence(a.tokens))

    p_shot = sub.add_parser("shot")
    p_shot.add_argument("path")
    p_shot.set_defaults(func=lambda a: print(f"[shot] {take_shot(a.path)} | {get_telemetry_line()}"))

    p_sample = sub.add_parser("sample")
    p_sample.add_argument("seconds", type=int, default=10, nargs="?")
    p_sample.add_argument("--out", default=None)
    p_sample.set_defaults(func=cmd_sample)

    p_stat = sub.add_parser("status")
    p_stat.set_defaults(func=lambda _a: print(get_telemetry_line()))

    p_stop = sub.add_parser("stop")
    p_stop.set_defaults(func=cmd_stop)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
