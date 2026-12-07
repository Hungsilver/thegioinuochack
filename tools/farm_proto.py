"""Prototype of the farm vision used by the Android app (FarmVision.kt).
farm_proto.py PNG  -> locate silo anchor, print lattice plot centers + per-plot color stats."""
import sys
import numpy as np
from PIL import Image
from numpy.lib.stride_tricks import sliding_window_view

S = 4
TPL_BOX = (736, 1332, 876, 1562)          # silo box in f9.png (reference camera)
P0_FROM_TPL = (-184, -150)                # plot(0,0) center relative to template top-left
DL, DR = np.array([-178, 109.5]), np.array([171, 107])
LATTICE = [(i, j) for i in range(5) for j in range(3)]

def load(f):
    return Image.open(f).convert("RGB")

def locate(im, tpl_img):
    g = np.array(im.convert("L").resize((im.width // S, im.height // S)), float)[: 1830 // S]
    t = np.array(tpl_img.convert("L").resize((tpl_img.width // S, tpl_img.height // S)), float)
    t = t - t.mean(); tn = np.sqrt((t * t).sum())
    win = sliding_window_view(g, t.shape)
    wc = win - win.mean(axis=(2, 3))[..., None, None]
    ncc = (wc * t).sum(axis=(2, 3)) / (np.sqrt((wc * wc).sum(axis=(2, 3))) * tn + 1e-6)
    y, x = np.unravel_index(ncc.argmax(), ncc.shape)
    return ncc.max(), x * S, y * S

def stats(arr, c):
    h, w = arr.shape[:2]
    ys, xs = np.mgrid[-80:81:4, -140:141:4]
    m = np.abs(xs) / 140 + np.abs(ys) / 80 <= 1
    px = []
    for dy, dx in zip(ys[m], xs[m]):
        x, y = int(c[0] + dx), int(c[1] + dy)
        if 0 <= x < w and 0 <= y < h:
            px.append(arr[y, x])
    px = np.array(px, int)
    if len(px) < 50:
        return None
    r, g, b = px[:, 0], px[:, 1], px[:, 2]
    return dict(
        soil=((r > g + 8) & (g > b + 8) & (r - b > 25) & (r < 200) & (r > 100)).mean(),
        green=((g > r + 15) & (g > b + 5)).mean(),
        gold=((r > 200) & (g > 150) & (b < 90)).mean(),
        water=((b > r + 25) & (b > g + 10)).mean(),
        n=len(px),
    )

if __name__ == "__main__":
    ref = load(sys.argv[2] if len(sys.argv) > 2 else
               "C:/Users/hungs/AppData/Local/Temp/claude/s/678186264015/scratchpad/shots/f9.png").crop(TPL_BOX)
    im = load(sys.argv[1]); arr = np.array(im)
    score, tx, ty = locate(im, ref)
    p0 = np.array([tx + P0_FROM_TPL[0], ty + P0_FROM_TPL[1]], float)
    print(f"silo ncc={score:.3f} at ({tx},{ty}) P00={p0.round()}")
    for (i, j) in LATTICE:
        c = p0 + i * DL + j * DR
        s = stats(arr, c)
        if s is None or not (150 < c[0] < 1080 and 150 < c[1] < 1830):
            continue
        print(f"({i},{j}) c=({c[0]:.0f},{c[1]:.0f}) " + " ".join(f"{k}={v:.2f}" for k, v in s.items() if k != "n"))
