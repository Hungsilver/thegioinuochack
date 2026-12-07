"""Explore the base map: pan the camera on a spiral and report where the farm silo appears.
Usage: python tools/find_farm.py  (phone on adb). Prints pan offsets and NCC scores."""
import subprocess, sys, io, math, time
import numpy as np, cv2
from PIL import Image
DEV = "58334192"
tpl = cv2.cvtColor(cv2.imread("android-app/app/src/main/assets/farm_anchor.png"), cv2.COLOR_BGR2GRAY)
def shot():
    png = subprocess.run(["adb", "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    return cv2.imdecode(np.frombuffer(png, np.uint8), cv2.IMREAD_GRAYSCALE)
def score(g):
    r = cv2.matchTemplate(g[:1830], tpl, cv2.TM_CCOEFF_NORMED)
    _, mx, _, loc = cv2.minMaxLoc(r); return mx, loc
def drag(dx, dy):
    x0, y0 = 540 - dx / 2, 1150 - dy / 2
    n = max(1, int(math.hypot(dx, dy) / 15))
    cmds = [f"input motionevent DOWN {x0:.0f} {y0:.0f}"] + [f"input motionevent MOVE {x0+dx*k/n:.0f} {y0+dy*k/n:.0f}" for k in range(1, n + 1)]
    cmds += [f"input motionevent MOVE {x0+dx:.0f} {y0+dy:.0f}"] * 6 + [f"input motionevent UP {x0+dx:.0f} {y0+dy:.0f}"]
    subprocess.run(["adb", "-s", DEV, "shell", ";".join(cmds)])
moves = [tuple(map(int, a.split(","))) for a in sys.argv[1:]] or [(0, 0)]
pos = [0, 0]
for dx, dy in moves:
    if dx or dy: drag(dx, dy); time.sleep(0.8)
    pos[0] += dx; pos[1] += dy
    s, loc = score(shot())
    print(f"pan {pos} score {s:.2f} at {loc}", flush=True)
