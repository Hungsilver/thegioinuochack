"""Builds the tool logo from the game's login background art (login_bg.jpg).

Usage: python design/make_logo.py <login_bg.jpg> <out_dir>
Outputs:
  logo_art.png        432x432 square art (adaptive-icon background, full bleed)
  logo_full.png       1024x1024 squircle logo with auto badge (store/web/README)
  logo_round.png      256x256 circular logo with badge (floating bubble, app header)
  favicon.png         64x64
"""
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter

SRC, OUT = Path(sys.argv[1]), Path(sys.argv[2])
OUT.mkdir(parents=True, exist_ok=True)
NAVY = (11, 27, 58)
GOLD = (255, 200, 61)
CYAN = (56, 214, 255)


def art_square(size):
    im = Image.open(SRC).convert("RGB")
    # Tuna + spyglass kid + bearded hero: the most recognisable part of the game's key art.
    im = im.crop((52, 452, 52 + 612, 452 + 612))
    im = ImageEnhance.Color(im).enhance(1.18)
    im = ImageEnhance.Contrast(im).enhance(1.08)
    im = im.resize((size, size), Image.LANCZOS)
    # Ocean-blue vignette so the icon reads as one shape on any wallpaper.
    vig = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(vig)
    for i in range(40):
        a = int(150 * (1 - i / 40) ** 2)
        d.rounded_rectangle([i * size / 160, i * size / 160, size - i * size / 160, size - i * size / 160],
                            radius=size * 0.2, outline=a, width=max(1, size // 160))
    tint = Image.new("RGB", (size, size), NAVY)
    im = Image.composite(tint, im, vig.filter(ImageFilter.GaussianBlur(size / 60)))
    return im


def badge(size, cx, cy, r):
    """Gold 'auto' badge: circular arrow around a play triangle (the tool's signature mark)."""
    layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.ellipse([cx - r * 1.12, cy - r * 1.12, cx + r * 1.12, cy + r * 1.12], fill=(255, 255, 255, 255))
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=NAVY + (255,))
    w = max(2, int(r * 0.16))
    d.arc([cx - r * 0.72, cy - r * 0.72, cx + r * 0.72, cy + r * 0.72], start=-60, end=230, fill=GOLD + (255,), width=w)
    # arrow head at the end of the arc (angle -60deg)
    import math
    ang = math.radians(-60)
    ax, ay = cx + r * 0.72 * math.cos(ang), cy + r * 0.72 * math.sin(ang)
    hs = r * 0.30
    d.polygon([(ax + hs * 0.9, ay - hs * 0.2), (ax - hs * 0.55, ay - hs * 0.55), (ax - hs * 0.1, ay + hs * 0.75)], fill=GOLD + (255,))
    t = r * 0.34
    d.polygon([(cx - t * 0.7, cy - t), (cx - t * 0.7, cy + t), (cx + t * 1.05, cy)], fill=CYAN + (255,))
    return layer


def squircle_mask(size, radius_ratio=0.23):
    m = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, size * 4 - 1, size * 4 - 1], radius=size * 4 * radius_ratio, fill=255)
    return m.resize((size, size), Image.LANCZOS)


def circle_mask(size):
    m = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(m).ellipse([0, 0, size * 4 - 1, size * 4 - 1], fill=255)
    return m.resize((size, size), Image.LANCZOS)


art_square(432).save(OUT / "logo_art.png")

S = 1024
full = art_square(S).convert("RGBA")
full.alpha_composite(badge(S, int(S * 0.79), int(S * 0.79), int(S * 0.15)))
canvas = Image.new("RGBA", (S, S), (0, 0, 0, 0))
canvas.paste(full, (0, 0), squircle_mask(S))
ring = ImageDraw.Draw(canvas)
ring.rounded_rectangle([6, 6, S - 7, S - 7], radius=S * 0.23, outline=(255, 255, 255, 90), width=10)
canvas.save(OUT / "logo_full.png")

R = 256
rnd = art_square(R).convert("RGBA")
rnd.alpha_composite(badge(R, int(R * 0.74), int(R * 0.74), int(R * 0.17)))
out = Image.new("RGBA", (R, R), (0, 0, 0, 0))
out.paste(rnd, (0, 0), circle_mask(R))
out.save(OUT / "logo_round.png")
canvas.resize((64, 64), Image.LANCZOS).save(OUT / "favicon.png")
canvas.resize((192, 192), Image.LANCZOS).save(OUT / "logo_192.png")
print("ok", list(p.name for p in OUT.iterdir()))

# Adaptive launcher icon: art background + badge foreground kept inside the 72/108 safe zone.
fg = badge(432, int(432 * 0.69), int(432 * 0.69), int(432 * 0.105))
fg.save(OUT / "ic_launcher_fg.png")

# Wide hero banner for the app header (top of the key art: sky, sea and heroes).
src = Image.open(SRC).convert("RGB")
w, h = src.size
crop_h = int(w * 420 / 1080)
top = int(h * 0.30)
hero = src.crop((0, top, w, top + crop_h)).resize((1080, 420), Image.LANCZOS)
hero = ImageEnhance.Color(hero).enhance(1.12)
hero.save(OUT / "hero_banner.jpg", quality=86)
print("extra ok", src.size)
