"""Pure-Pillow computer vision analyzer for Thế Giới Nước Sinh Tồn factory screens."""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Optional

from PIL import Image, ImageChops, ImageStat

BASE_DIR = Path(__file__).resolve().parent

# Calibrated coordinates for 1080x2340 (and 1080x2336 H.264 crop from scrcpy)
PREV_FACTORY_BTN = (45, 785)
NEXT_FACTORY_BTN = (1035, 785)
PRODUCE_BTN = (755, 2215)
BACK_BTN = (75, 2205)
COLLECT_TRAY_BTN = (850, 1070)

QUEUE_XS = (115, 285, 455, 625, 795, 965)
QUEUE_Y = 1340

RECIPE_XS = (170, 355, 540, 725, 910)
RECIPE_YS = (1545, 1720)

TITLE_BOX = (180, 1185, 860, 1255)
TITLE_ID_BOX = (180, 1185, 840, 1255)
DETAIL_PANEL_BOX = (80, 1845, 520, 2060)
KHO_TEXT_BOX = (343, 1982, 475, 2028)
REQ_TEXT_BOX = (510, 1985, 1050, 2050)
COLLECT_TRAY_BOX = (720, 1045, 980, 1125)

HEADER_SAMPLE_BOX = (180, 2290, 500, 2320)
PANEL_BG_SAMPLE_BOX = (35, 1480, 75, 1750)
PRODUCE_BTN_SAMPLE_BOX = (650, 2170, 880, 2240)

EXPECTED_HEADER_RGB = (56, 56, 118)
EXPECTED_PANEL_BG_RGB = (229, 233, 244)
EXPECTED_PRODUCE_BTN_RGB = (84, 113, 176)

EMPTY_QUEUE_STD_THRESHOLD = 12.0
UNLOCKED_GREEN_MARGIN = 30.0
RED_MISSING_PIXEL_THRESHOLD = 15
COLLECT_YELLOW_PIXEL_THRESHOLD = 250
SAME_TITLE_DIFF_THRESHOLD = 15.0
TITLE_CHANGED_DIFF_THRESHOLD = 24.0


def _load_json(path: Path) -> dict:
    if not path.is_file():
        return {}
    return json.loads(path.read_text(encoding="utf-8"))


DIGIT_TEMPLATES: dict[str, list[float]] = _load_json(BASE_DIR / "digit_templates.json")
FACTORY_SIGNATURES: dict[str, list[int]] = _load_json(BASE_DIR / "factory_titles.json")


@dataclass
class QueueStatus:
    occupied: int
    empty: int
    slot_occupied: list[bool]


@dataclass
class RecipeInfo:
    slot_idx: int
    stock: Optional[int]
    cap: Optional[int]
    missing_materials: bool


def recipe_slot_center(slot_idx: int) -> tuple[int, int]:
    """Return (x, y) tap coordinates for recipe slot 0..9."""
    row, col = divmod(slot_idx, 5)
    return RECIPE_XS[col], RECIPE_YS[row]


def mean_image_diff(img1: Image.Image, img2: Image.Image) -> float:
    """Average per-channel absolute pixel difference between two equal-size RGB images."""
    diff = ImageChops.difference(img1, img2)
    hist = diff.histogram()
    total_channels = img1.width * img1.height * 3
    if total_channels == 0:
        return 0.0
    return sum(v * (idx % 256) for idx, v in enumerate(hist)) / total_channels


def get_title_crop(img: Image.Image) -> Image.Image:
    return img.crop(TITLE_BOX).convert("RGB")


def get_detail_crop(img: Image.Image) -> Image.Image:
    return img.crop(DETAIL_PANEL_BOX).convert("RGB")


def titles_are_same(title1: Image.Image, title2: Image.Image) -> bool:
    return mean_image_diff(title1, title2) < SAME_TITLE_DIFF_THRESHOLD


def is_factory_screen(img: Image.Image) -> bool:
    """Verify the frame is a valid production factory screen (prevents blind clicks).

    Uses stationary header + panel background regions (immune to button-press animations).
    """
    if img.width < 1080 or img.height < 2300:
        return False
    hdr = ImageStat.Stat(img.crop(HEADER_SAMPLE_BOX)).mean
    bg = ImageStat.Stat(img.crop(PANEL_BG_SAMPLE_BOX)).mean
    btn = ImageStat.Stat(img.crop(PRODUCE_BTN_SAMPLE_BOX)).mean
    hdr_ok = all(abs(hdr[i] - EXPECTED_HEADER_RGB[i]) <= 30 for i in range(3))
    bg_ok = all(abs(bg[i] - EXPECTED_PANEL_BG_RGB[i]) <= 28 for i in range(3))
    # Allow wider tolerance on button due to press-bounce brightness animation
    btn_ok = all(abs(btn[i] - EXPECTED_PRODUCE_BTN_RGB[i]) <= 55 for i in range(3))
    return hdr_ok and bg_ok and btn_ok


def identify_factory(img: Image.Image) -> Optional[str]:
    """Match the title bar against known factory signatures for human-readable logs."""
    if not FACTORY_SIGNATURES:
        return None
    crop = img.crop(TITLE_ID_BOX).convert("L").resize((80, 14), Image.Resampling.BILINEAR)
    vec = list(crop.get_flattened_data())
    best_name: Optional[str] = None
    best_err = float("inf")
    for name, ref in FACTORY_SIGNATURES.items():
        if len(ref) != len(vec):
            continue
        err = sum(abs(vec[i] - ref[i]) for i in range(len(vec))) / len(vec)
        if err < best_err:
            best_err = err
            best_name = name
    return best_name if best_err < 28.0 else None


def get_queue_status(img: Image.Image) -> QueueStatus:
    """Detect how many of the 6 production queue slots are occupied vs empty."""
    slot_occupied: list[bool] = []
    for x in QUEUE_XS:
        box = img.crop((x - 40, QUEUE_Y - 40, x + 40, QUEUE_Y + 40))
        st = ImageStat.Stat(box)
        avg_std = sum(st.stddev) / 3.0
        slot_occupied.append(avg_std >= EMPTY_QUEUE_STD_THRESHOLD)
    occupied = sum(slot_occupied)
    return QueueStatus(occupied=occupied, empty=len(QUEUE_XS) - occupied, slot_occupied=slot_occupied)


def get_unlocked_recipes(img: Image.Image) -> list[int]:
    """Return indices (0..9) of unlocked (bright green background) recipe slots."""
    unlocked: list[int] = []
    for idx in range(10):
        x, y = recipe_slot_center(idx)
        box = img.crop((x - 52, y - 52, x - 26, y - 26))
        r, g, b = ImageStat.Stat(box).mean
        if (g - max(r, b)) > UNLOCKED_GREEN_MARGIN:
            unlocked.append(idx)
    return unlocked


def get_selected_recipe_slot(img: Image.Image, unlocked_slots: list[int]) -> int:
    """Detect which unlocked recipe slot currently has the bright cyan selection glow."""
    if not unlocked_slots:
        return 0
    if len(unlocked_slots) == 1:
        return unlocked_slots[0]

    def glow_score(idx: int) -> float:
        x, y = recipe_slot_center(idx)
        box = img.crop((x - 76, y - 76, x - 56, y - 56))
        _, g, b = ImageStat.Stat(box).mean
        return g + b

    return max(unlocked_slots, key=glow_score)


def count_red_missing_pixels(img: Image.Image) -> int:
    """Count bright-red text pixels inside the 'Yêu Cầu Sản Xuất' requirement strip."""
    req = img.crop(REQ_TEXT_BOX).convert("RGB")
    return sum(
        1 for (r, g, b) in req.get_flattened_data()
        if r > 170 and g < 85 and b < 85
    )


def has_red_missing_material(img: Image.Image) -> bool:
    """Return True if any ingredient requirement is displayed in red (insufficient)."""
    return count_red_missing_pixels(img) >= RED_MISSING_PIXEL_THRESHOLD


def count_collect_yellow_pixels(img: Image.Image) -> int:
    """Count bright-yellow pixels of the 'Có thể nhận' pickup tray above the factory header."""
    box = img.crop(COLLECT_TRAY_BOX).convert("RGB")
    return sum(
        1 for (r, g, b) in box.get_flattened_data()
        if r > 210 and g > 180 and b < 90
    )


def has_collectible_items(img: Image.Image) -> bool:
    """Return True if finished items are waiting in the 'Có thể nhận' tray."""
    return count_collect_yellow_pixels(img) >= COLLECT_YELLOW_PIXEL_THRESHOLD


def _segment_kho_glyphs(img: Image.Image) -> list[list[float]]:
    crop = img.crop(KHO_TEXT_BOX).convert("L")
    w, h = crop.size
    px = crop.load()
    cols = [any(px[x, y] < 175 for y in range(h)) for x in range(w)]

    spans: list[tuple[int, int]] = []
    in_seg = False
    start = 0
    for x, active in enumerate(cols):
        if active and not in_seg:
            start = x
            in_seg = True
        elif not active and in_seg:
            if x - start >= 2:
                spans.append((start, x))
            in_seg = False
    if in_seg and w - start >= 2:
        spans.append((start, w))

    glyphs: list[list[float]] = []
    for x0, x1 in spans:
        ys = [y for y in range(h) for x in range(x0, x1) if px[x, y] < 175]
        if not ys:
            continue
        y0, y1 = min(ys), max(ys) + 1
        g = crop.crop((x0, y0, x1, y1)).resize((12, 18), Image.Resampling.BILINEAR)
        vals = [max(0, min(255, int(232 - v))) for v in g.get_flattened_data()]
        mx = max(vals) or 1
        glyphs.append([v / mx for v in vals])
    return glyphs


def read_selected_stock(img: Image.Image) -> tuple[Optional[int], Optional[int]]:
    """Read `Kho: X/Y` from the selected recipe panel -> (stock, cap)."""
    if not DIGIT_TEMPLATES:
        return None, None
    glyphs = _segment_kho_glyphs(img)
    if not glyphs:
        return None, None

    chars: list[str] = []
    for vec in glyphs:
        best_ch = min(
            DIGIT_TEMPLATES,
            key=lambda c: sum((vec[i] - DIGIT_TEMPLATES[c][i]) ** 2 for i in range(len(vec))),
        )
        chars.append(best_ch)
    text = "".join(chars)
    if "/" not in text:
        return None, None
    left, right = text.split("/", 1)
    if left.isdigit() and right.isdigit():
        return int(left), int(right)
    return None, None
