#!/usr/bin/env python3
"""
Record live Android screen video + raw touch gestures (tap/drag) via ADB and slice them into
annotated step-by-step screenshots + a storyboard for fast bot reverse-engineering.

Usage:
  python tools/record_demo.py start   --dev 192.168.0.105:38747 --out <dir> [--limit 180]
  python tools/record_demo.py stop    --out <dir>
  python tools/record_demo.py extract --out <dir>
"""

import argparse
import json
import math
import os
import pathlib
import re
import signal
import subprocess
import sys
import threading
import time
from typing import Any, Dict, List, Optional, Tuple

import cv2
from PIL import Image, ImageDraw, ImageFont


def adb(dev: str, *args: str, check: bool = False) -> subprocess.CompletedProcess:
    cmd = ["adb", "-s", dev, *args]
    return subprocess.run(cmd, capture_output=True, text=True, check=check)


def ensure_connected(dev: str) -> None:
    subprocess.run(["adb", "start-server"], capture_output=True, check=False)
    if ":" in dev:
        subprocess.run(["adb", "connect", dev], capture_output=True, text=True, check=False)


def detect_screen_size(dev: str) -> Tuple[int, int]:
    res = adb(dev, "shell", "wm", "size")
    m = re.search(r"(\d+)x(\d+)", res.stdout or "")
    if m:
        return int(m.group(1)), int(m.group(2))
    return 1080, 2340


def detect_touch_device(dev: str) -> Tuple[str, int, int]:
    res = adb(dev, "shell", "getevent", "-p")
    cur_dev: Optional[str] = None
    has_x: Optional[int] = None
    has_y: Optional[int] = None
    for line in (res.stdout or "").splitlines():
        m_dev = re.match(r"add device \d+:\s+(\S+)", line.strip())
        if m_dev:
            if cur_dev and has_x is not None and has_y is not None:
                return cur_dev, has_x, has_y
            cur_dev = m_dev.group(1)
            has_x = None
            has_y = None
            continue
        m_abs = re.search(r"(0035|0036)\s*:.*?\bmax\s+(\d+)", line)
        if m_abs:
            if m_abs.group(1) == "0035":
                has_x = int(m_abs.group(2))
            else:
                has_y = int(m_abs.group(2))
    if cur_dev and has_x is not None and has_y is not None:
        return cur_dev, has_x, has_y
    raise RuntimeError("Could not detect touchscreen input device with 0035/0036 axes")


def phone_uptime(dev: str) -> float:
    # getevent -lt uses CLOCK_MONOTONIC (excludes deep sleep), while /proc/uptime uses BOOTTIME.
    # dumpsys power reports uptimeMillis via mLastScreenBrightnessBoostTime=0 (<uptime_ms> ms ago).
    res = adb(dev, "shell", "dumpsys power | grep mLastScreenBrightnessBoostTime")
    m = re.search(r"mLastScreenBrightnessBoostTime=0\s+\((\d+)\s+ms ago\)", res.stdout or "")
    if m:
        return int(m.group(1)) / 1000.0
    res2 = adb(dev, "shell", "cat", "/proc/uptime")
    return float((res2.stdout or "0").strip().split()[0])


def cmd_start(args: argparse.Namespace) -> int:
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    ensure_connected(args.dev)

    sw, sh = detect_screen_size(args.dev)
    ev_dev, max_x, max_y = detect_touch_device(args.dev)
    remote_mp4 = "/sdcard/tgn_demo.mp4"
    # Clean any stale remote file and stray processes first
    adb(args.dev, "shell", "pkill", "-2", "screenrecord")
    adb(args.dev, "shell", "pkill", "-f", "getevent -lt")
    adb(args.dev, "shell", "rm", "-f", remote_mp4)

    cap_w = sw // 2 if sw >= 720 else sw
    cap_h = sh // 2 if sh >= 720 else sh
    cap_w -= cap_w % 2
    cap_h -= cap_h % 2

    raw_log = out / "raw_events.log"
    ev_proc = subprocess.Popen(
        ["adb", "-s", args.dev, "shell", "getevent", "-lt", ev_dev],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    sr_proc = subprocess.Popen(
        [
            "adb",
            "-s",
            args.dev,
            "shell",
            "screenrecord",
            "--size",
            f"{cap_w}x{cap_h}",
            "--bit-rate",
            "3000000",
            "--time-limit",
            str(args.limit),
            remote_mp4,
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    t_up = phone_uptime(args.dev)
    meta = {
        "dev": args.dev,
        "event_dev": ev_dev,
        "max_x": max_x,
        "max_y": max_y,
        "screen_w": sw,
        "screen_h": sh,
        "cap_w": cap_w,
        "cap_h": cap_h,
        "uptime_start": t_up,
        "remote_mp4": remote_mp4,
        "limit_sec": args.limit,
        "started_wall": time.strftime("%Y-%m-%d %H:%M:%S"),
    }
    (out / "meta.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")

    stop_flag = threading.Event()

    def pump_events() -> None:
        with open(raw_log, "wb") as f:
            assert ev_proc.stdout is not None
            for line in iter(ev_proc.stdout.readline, b""):
                f.write(line)
                f.flush()
                if stop_flag.is_set():
                    break

    t_ev = threading.Thread(target=pump_events, daemon=True)
    t_ev.start()

    def handle_sig(_signum: int, _frame: Any) -> None:
        stop_flag.set()

    signal.signal(signal.SIGINT, handle_sig)
    signal.signal(signal.SIGTERM, handle_sig)

    print(
        f"RECORDING_STARTED dev={args.dev} touch={ev_dev} size={sw}x{sh} cap={cap_w}x{cap_h} uptime={t_up:.3f}",
        flush=True,
    )
    while not stop_flag.is_set():
        if sr_proc.poll() is not None:
            break
        time.sleep(0.25)

    stop_flag.set()
    for p in (ev_proc, sr_proc):
        if p.poll() is None:
            try:
                p.terminate()
            except Exception:
                pass
    t_ev.join(timeout=1.0)
    return 0


def cmd_stop(args: argparse.Namespace) -> int:
    out = pathlib.Path(args.out)
    meta = json.loads((out / "meta.json").read_text(encoding="utf-8"))
    dev = meta["dev"]
    remote_mp4 = meta["remote_mp4"]
    ensure_connected(dev)

    adb(dev, "shell", "pkill", "-2", "screenrecord")
    deadline = time.time() + 5.0
    while time.time() < deadline:
        r = adb(dev, "shell", "pidof", "screenrecord")
        if not (r.stdout or "").strip():
            break
        time.sleep(0.25)
    time.sleep(0.5)
    adb(dev, "shell", "pkill", "-f", "getevent -lt")

    local_mp4 = out / "demo.mp4"
    pull = subprocess.run(["adb", "-s", dev, "pull", remote_mp4, str(local_mp4)], capture_output=True, text=True)
    if pull.returncode != 0 or not local_mp4.is_file():
        raise RuntimeError(f"Failed to pull {remote_mp4}: {pull.stdout} {pull.stderr}")
    adb(dev, "shell", "rm", "-f", remote_mp4)
    print(f"PULLED_VIDEO {local_mp4} ({local_mp4.stat().st_size} bytes)")
    return cmd_extract(args)


def parse_gestures(raw_path: pathlib.Path, meta: Dict[str, Any]) -> List[Dict[str, Any]]:
    rx_line = re.compile(r"^\[\s*([0-9]+\.[0-9]+)\]\s+(\S+)\s+(\S+)\s+(\S+)")
    sx = meta["screen_w"] / max(1, meta["max_x"])
    sy = meta["screen_h"] / max(1, meta["max_y"])
    up0 = float(meta["uptime_start"])

    gestures: List[Dict[str, Any]] = []
    active = False
    t_down = 0.0
    cur_x = 0
    cur_y = 0
    start_x: Optional[int] = None
    start_y: Optional[int] = None
    pts: List[Tuple[float, int, int]] = []

    def finish(t_up: float) -> None:
        nonlocal active, start_x, start_y, pts
        if not active or start_x is None or start_y is None:
            active = False
            start_x = start_y = None
            pts = []
            return
        x0 = round(start_x * sx)
        y0 = round(start_y * sy)
        x1 = round(cur_x * sx)
        y1 = round(cur_y * sy)
        dist = math.hypot(x1 - x0, y1 - y0)
        dur_ms = max(1, int(round((t_up - t_down) * 1000)))
        kind = "drag" if (dist >= 25.0 or dur_ms >= 600) else "tap"
        gestures.append(
            {
                "index": len(gestures) + 1,
                "type": kind,
                "t_rel": round(max(0.0, t_down - up0), 3),
                "t_up_rel": round(max(0.0, t_up - up0), 3),
                "dur_ms": dur_ms,
                "x0": x0,
                "y0": y0,
                "x1": x1,
                "y1": y1,
            }
        )
        active = False
        start_x = start_y = None
        pts = []

    for line in raw_path.read_text(encoding="utf-8", errors="replace").splitlines():
        m = rx_line.match(line.strip())
        if not m:
            continue
        ts = float(m.group(1))
        code = m.group(3)
        val_s = m.group(4)
        if code == "ABS_MT_POSITION_X":
            cur_x = int(val_s, 16)
            if active and start_x is None:
                start_x = cur_x
        elif code == "ABS_MT_POSITION_Y":
            cur_y = int(val_s, 16)
            if active and start_y is None:
                start_y = cur_y
        elif code == "ABS_MT_TRACKING_ID":
            val = int(val_s, 16)
            if val != 0xFFFFFFFF and not active:
                active = True
                t_down = ts
                start_x = None
                start_y = None
            elif val == 0xFFFFFFFF and active:
                finish(ts)
        elif code == "BTN_TOUCH":
            if val_s == "DOWN" and not active:
                active = True
                t_down = ts
            elif val_s == "UP" and active:
                finish(ts)
        elif code == "SYN_REPORT" and active and start_x is not None and start_y is not None:
            pts.append((ts, cur_x, cur_y))

    return gestures


def read_frame_at(cap: cv2.VideoCapture, sec: float) -> Optional[Image.Image]:
    cap.set(cv2.CAP_PROP_POS_MSEC, max(0.0, sec * 1000.0))
    ok, bgr = cap.read()
    if not ok or bgr is None:
        return None
    rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
    return Image.fromarray(rgb)


def annotate(im: Image.Image, g: Dict[str, Any], sw: int, sh: int) -> Image.Image:
    out = im.copy()
    draw = ImageDraw.Draw(out)
    sx = out.width / float(sw)
    sy = out.height / float(sh)
    x0, y0 = int(g["x0"] * sx), int(g["y0"] * sy)
    x1, y1 = int(g["x1"] * sx), int(g["y1"] * sy)
    r = max(12, out.width // 32)
    color = (255, 50, 50) if g["type"] == "tap" else (255, 210, 40)
    draw.ellipse((x0 - r, y0 - r, x0 + r, y0 + r), outline=color, width=4)
    draw.line((x0 - r - 6, y0, x0 + r + 6, y0), fill=color, width=2)
    draw.line((x0, y0 - r - 6, x0, y0 + r + 6), fill=color, width=2)
    if g["type"] == "drag":
        draw.line((x0, y0, x1, y1), fill=(255, 210, 40), width=4)
        draw.ellipse((x1 - 7, y1 - 7, x1 + 7, y1 + 7), fill=(80, 255, 120))
    label = f"#{g['index']} {g['type']} ({g['x0']},{g['y0']}) t={g['t_rel']:.1f}s"
    tx = max(6, min(out.width - 230, x0 - 40))
    ty = y0 - r - 24 if y0 > r + 28 else y0 + r + 8
    draw.rectangle((tx - 4, ty - 2, tx + len(label) * 7 + 4, ty + 16), fill=(10, 14, 28))
    draw.text((tx, ty), label, fill=(255, 255, 255))
    return out


def cmd_extract(args: argparse.Namespace) -> int:
    out = pathlib.Path(args.out)
    meta = json.loads((out / "meta.json").read_text(encoding="utf-8"))
    raw_path = out / "raw_events.log"
    mp4_path = out / "demo.mp4"
    gestures = parse_gestures(raw_path, meta)
    (out / "gestures.json").write_text(json.dumps(gestures, indent=2, ensure_ascii=False), encoding="utf-8")

    cap = cv2.VideoCapture(str(mp4_path))
    if not cap.isOpened():
        raise RuntimeError(f"Cannot open video {mp4_path}")
    fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    nframes = cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0
    dur = nframes / max(1.0, fps)

    frames_dir = out / "frames"
    frames_dir.mkdir(parents=True, exist_ok=True)
    thumbs: List[Image.Image] = []

    print(f"\nVIDEO duration={dur:.2f}s fps={fps:.1f} gestures={len(gestures)}")
    print(f"{'#':>3}  {'t_rel':>6}  {'type':>4}  {'from':>11}  {'to':>11}  {'dur_ms':>6}")
    for i, g in enumerate(gestures):
        next_t = gestures[i + 1]["t_rel"] if i + 1 < len(gestures) else dur
        t_clean = max(0.0, min(dur - 0.05, g["t_rel"] - 0.12))
        t_after = min(dur - 0.05, max(g["t_up_rel"] + 0.15, min(g["t_up_rel"] + 0.70, next_t - 0.08)))
        clean = read_frame_at(cap, t_clean)
        if clean is not None:
            clean.save(frames_dir / f"step_{g['index']:02d}_clean.jpg", quality=90)
            ann = annotate(clean, g, meta["screen_w"], meta["screen_h"])
            ann.save(frames_dir / f"step_{g['index']:02d}_before.jpg", quality=90)
            thumbs.append(ann.resize((270, 585), Image.Resampling.LANCZOS))
        after = read_frame_at(cap, t_after)
        if after is not None:
            after.save(frames_dir / f"step_{g['index']:02d}_after.jpg", quality=90)
        p0 = f"({g['x0']},{g['y0']})"
        p1 = f"({g['x1']},{g['y1']})"
        print(f"{g['index']:>3}  {g['t_rel']:>5.2f}s  {g['type']:>4}  {p0:>11}  {p1:>11}  {g['dur_ms']:>6}")

    cap.release()
    if thumbs:
        cols = 4
        rows = (len(thumbs) + cols - 1) // cols
        board = Image.new("RGB", (cols * 270 + (cols + 1) * 8, rows * 585 + (rows + 1) * 8), (16, 22, 38))
        for idx, th in enumerate(thumbs):
            r, c = divmod(idx, cols)
            board.paste(th, (8 + c * 278, 8 + r * 593))
        board.save(out / "storyboard.jpg", quality=88)
        print(f"STORYBOARD {out / 'storyboard.jpg'}")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p_start = sub.add_parser("start")
    p_start.add_argument("--dev", required=True)
    p_start.add_argument("--out", required=True)
    p_start.add_argument("--limit", type=int, default=180)

    p_stop = sub.add_parser("stop")
    p_stop.add_argument("--out", required=True)

    p_ext = sub.add_parser("extract")
    p_ext.add_argument("--out", required=True)

    args = ap.parse_args()
    if args.cmd == "start":
        return cmd_start(args)
    if args.cmd == "stop":
        return cmd_stop(args)
    return cmd_extract(args)


if __name__ == "__main__":
    raise SystemExit(main())
