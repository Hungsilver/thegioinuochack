"""Safe, turbo-speed Merge-2 ('Hợp nhất') grinding bot for Thế Giới Nước Sinh Tồn."""

from __future__ import annotations

import argparse
import hashlib
import json
import logging
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Optional, Union

import numpy as np
from PIL import Image

from adb_client import ADBClient, ADBError
from scrcpy_client import ScrcpyClient

BASE_DIR = Path(__file__).resolve().parent
DEFAULT_CONFIG_PATH = BASE_DIR / "config.json"

# Grid geometry calibrated for Redmi K20 Pro (1080x2340 / 1080x2336)
GRID_X0 = 75.0
GRID_Y0 = 660.0
CELL_STEP = 132.28
CELL_SIZE = 132
ROWS = 9
COLS = 7

# Floating "18+" badge on the left edge overlaps (r=3,c=0) bottom-left and (r=4,c=0) top-left
BADGE18_X_MAX = 108
BADGE18_Y_MIN = 1080
BADGE18_Y_MAX = 1250

# Customer order trays at the top of the board
ORDER_SLOTS = [
    (0, (10, 380, 315, 595)),
    (1, (335, 380, 665, 595)),
    (2, (675, 380, 1005, 595)),
]

BackendType = Union[ScrcpyClient, ADBClient]


@dataclass(frozen=True)
class SpeedProfile:
    name: str
    max_fps: int
    swipe_ms: int
    swipe_steps: int
    swipe_end_hold_ms: int
    inter_swipe_sec: float
    merge_wait_timeout: float
    merge_settle_sec: float
    tap_gap_sec: float
    select_gap_sec: float
    burst_settle_sec: float
    deliver_sleep_sec: float
    max_burst: int


SPEED_PROFILES: dict[str, SpeedProfile] = {
    "normal": SpeedProfile(
        name="normal",
        max_fps=15,
        swipe_ms=160,
        swipe_steps=10,
        swipe_end_hold_ms=25,
        inter_swipe_sec=0.10,
        merge_wait_timeout=0.50,
        merge_settle_sec=0.12,
        tap_gap_sec=0.18,
        select_gap_sec=0.16,
        burst_settle_sec=0.25,
        deliver_sleep_sec=0.65,
        max_burst=3,
    ),
    "fast": SpeedProfile(
        name="fast",
        max_fps=30,
        swipe_ms=115,
        swipe_steps=7,
        swipe_end_hold_ms=18,
        inter_swipe_sec=0.07,
        merge_wait_timeout=0.40,
        merge_settle_sec=0.08,
        tap_gap_sec=0.11,
        select_gap_sec=0.12,
        burst_settle_sec=0.20,
        deliver_sleep_sec=0.65,
        max_burst=6,
    ),
    "turbo": SpeedProfile(
        name="turbo",
        max_fps=30,
        swipe_ms=95,
        swipe_steps=6,
        swipe_end_hold_ms=15,
        inter_swipe_sec=0.06,
        merge_wait_timeout=0.45,
        merge_settle_sec=0.06,
        tap_gap_sec=0.085,
        select_gap_sec=0.10,
        burst_settle_sec=0.16,
        deliver_sleep_sec=0.65,
        max_burst=8,
    ),
}

# Precompute static 32x32 foreground geometry mask (outside border & bottom-right triangle)
_YY32, _XX32 = np.mgrid[0:32, 0:32]
_BASE_MASK32 = (_XX32 >= 2) & (_XX32 <= 29) & (_YY32 >= 2) & (_YY32 <= 29) & ((_XX32 + _YY32) <= 37)


def setup_logging(verbose: bool = False) -> logging.Logger:
    log = logging.getLogger("auto_merge")
    log.setLevel(logging.DEBUG if verbose else logging.INFO)
    log.handlers.clear()

    fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", datefmt="%H:%M:%S")
    sh = logging.StreamHandler(sys.stdout)
    sh.setFormatter(fmt)
    log.addHandler(sh)

    fh = logging.FileHandler(BASE_DIR / "merge.log", encoding="utf-8")
    fh.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] %(message)s"))
    log.addHandler(fh)
    return log


def cell_bbox(r: int, c: int) -> tuple[int, int, int, int]:
    x1 = int(round(GRID_X0 + c * CELL_STEP))
    y1 = int(round(GRID_Y0 + r * CELL_STEP))
    return x1, y1, x1 + CELL_SIZE, y1 + CELL_SIZE


def cell_center(r: int, c: int) -> tuple[int, int]:
    x1, y1, x2, y2 = cell_bbox(r, c)
    return (x1 + x2) // 2, (y1 + y2) // 2


def is_checkerboard_bg(rgb: np.ndarray) -> np.ndarray:
    """Return boolean mask of Merge-2 blue checkerboard background pixels."""
    r = rgb[..., 0].astype(np.int16)
    g = rgb[..., 1].astype(np.int16)
    b = rgb[..., 2].astype(np.int16)
    d_light = np.abs(r - 127) + np.abs(g - 173) + np.abs(b - 233)
    d_dark = np.abs(r - 110) + np.abs(g - 154) + np.abs(b - 220)
    return (np.minimum(d_light, d_dark) < 42) & (b > 190) & (g > 130) & (r < 148)


def is_merge_screen(img: Image.Image) -> tuple[bool, str]:
    """Verify the active screen is the un-dimmed Merge-2 ('Hợp nhất') board."""
    w, h = img.size
    if w < 1000 or h < 2290:
        return False, f"Kích thước màn hình lạ: {w}x{h}"

    arr = np.asarray(img)

    # Top-left (i) button has bright blue/lavender tone
    top_i = arr[10:72, 10:68]
    if float(top_i[..., 2].mean()) < 140:
        return False, "Mất nút (i) góc trên trái (có thể đang mở popup)"

    # Yellow energy bolt icon (85, 10, 140, 75)
    bolt = arr[10:75, 85:140]
    bolt_yellow = ((bolt[..., 0] > 200) & (bolt[..., 1] > 180) & (bolt[..., 2] < 95)).mean()
    if bolt_yellow < 0.05:
        return False, "Không thấy biểu tượng tia sét Thể Lực (màn hình bị che hoặc đã thoát)"

    # Blue diamond icon (460, 12, 520, 72)
    diam = arr[12:72, 460:520]
    diam_blue = ((diam[..., 2] > 170) & (diam[..., 2].astype(int) - diam[..., 0].astype(int) > 35)).mean()
    if diam_blue < 0.05:
        return False, "Không thấy biểu tượng Kim Cương trên HUD"

    # Bottom buttons: Kho Chứa (15, 2135, 155, 2285) and Quê Hương (865, 2135, 1065, 2285)
    kho = arr[2135:2285, 15:155]
    que = arr[2135:2285, 865:1065]
    if float(kho.mean()) < 110.0 or float(que.mean()) < 110.0:
        return False, "Thanh nút dưới bị tối/che bởi popup"

    return True, "ok"


@dataclass
class CellInfo:
    r: int
    c: int
    kind: str  # EMPTY, CRATE, COBWEB, GENERATOR, ITEM
    has_checkmark: bool = False
    is_selected: bool = False
    small: Optional[np.ndarray] = None  # 32x32 float RGB
    fg_mask: Optional[np.ndarray] = None  # 32x32 bool
    fg_count: int = 0
    mean_rgb: Optional[np.ndarray] = None  # (3,) float32
    sig_hash: str = ""


def _badge18_local_mask(x1: int, y1: int, h: int, w: int) -> np.ndarray:
    """Boolean mask of pixels NOT covered by the floating 18+ badge."""
    if x1 >= BADGE18_X_MAX or (y1 + h) <= BADGE18_Y_MIN or y1 >= BADGE18_Y_MAX:
        return np.ones((h, w), dtype=bool)
    yy, xx = np.mgrid[y1 : y1 + h, x1 : x1 + w]
    return ~((xx < BADGE18_X_MAX) & (yy >= BADGE18_Y_MIN) & (yy <= BADGE18_Y_MAX))


def classify_cell(arr: np.ndarray, r: int, c: int) -> CellInfo:
    x1, y1, x2, y2 = cell_bbox(r, c)
    cell = arr[y1:y2, x1:x2]
    valid = _badge18_local_mask(x1, y1, CELL_SIZE, CELL_SIZE)
    all_valid = (x1 >= BADGE18_X_MAX) or ((y1 + CELL_SIZE) <= BADGE18_Y_MIN) or (y1 >= BADGE18_Y_MAX)

    # Inner region for empty-cell check
    inner = cell[14:-14, 14:-14]
    inner_bg = is_checkerboard_bg(inner)
    if all_valid:
        bg_ratio = float(inner_bg.mean())
    else:
        inner_valid = valid[14:-14, 14:-14]
        bg_ratio = float(inner_bg[inner_valid].mean()) if inner_valid.any() else 0.0

    # Top-left quadrant (crate covers whole cell including top-left)
    tl = cell[12:48, 12:48]
    if all_valid:
        tl_nonblue = float((~is_checkerboard_bg(tl)).mean())
    else:
        tl_valid = valid[12:48, 12:48]
        tl_nonblue = float((~is_checkerboard_bg(tl))[tl_valid].mean()) if tl_valid.any() else 0.0

    # Bottom-right corner (cobweb triangle vs generator lightning bolt)
    br = cell[92:124, 92:124]
    br_nonblue = float((~is_checkerboard_bg(br)).mean())

    lr = cell[84:124, 84:124]
    lr_yellow = float(((lr[..., 0] > 220) & (lr[..., 1] > 195) & (lr[..., 2] < 85)).mean())

    # Green checkmark in bottom-left/middle
    bl = cell[70:124, 15:95]
    green_chk = float(
        (
            (bl[..., 1] > 170)
            & (bl[..., 1].astype(np.int16) - bl[..., 0].astype(np.int16) > 60)
            & (bl[..., 1].astype(np.int16) - bl[..., 2].astype(np.int16) > 80)
        ).mean()
    )
    has_chk = green_chk > 0.035

    # Green-cyan selection brackets at corners
    tl_corner = cell[4:22, 4:22]
    br_corner = cell[110:128, 110:128]
    sel_tl = ((tl_corner[..., 1] > 220) & (tl_corner[..., 0] < 130) & (tl_corner[..., 2] > 130)).mean()
    sel_br = ((br_corner[..., 1] > 220) & (br_corner[..., 0] < 130) & (br_corner[..., 2] > 130)).mean()
    is_sel = (sel_tl > 0.08) and (sel_br > 0.08)

    if bg_ratio > 0.91:
        kind = "EMPTY"
    elif tl_nonblue > 0.68 and br_nonblue > 0.85:
        kind = "CRATE"
    elif lr_yellow > 0.065:
        kind = "GENERATOR"
    elif br_nonblue > 0.78 and tl_nonblue <= 0.68:
        kind = "COBWEB"
    else:
        kind = "ITEM"

    info = CellInfo(r=r, c=c, kind=kind, has_checkmark=has_chk, is_selected=is_sel)
    if kind in ("ITEM", "COBWEB"):
        # Fast 4x4 box-averaged downsample -> smooth 32x32x3 float32
        small = cell[:128, :128].reshape(32, 4, 32, 4, 3).mean(axis=(1, 3)).astype(np.float32)
        mask = _BASE_MASK32 if all_valid else (_BASE_MASK32 & valid[2:130:4, 2:130:4])
        bg = is_checkerboard_bg(small)
        chk = (small[..., 1] > 165) & (small[..., 1] - small[..., 0] > 55) & (small[..., 1] - small[..., 2] > 70)
        fg = mask & (~bg) & (~chk)
        fg_cnt = int(fg.sum())
        info.small = small
        info.fg_mask = fg
        info.fg_count = fg_cnt
        if fg_cnt >= 8:
            info.mean_rgb = small[fg].mean(axis=0)
        # Coarse visual hash for caching failed merges
        q = (small[::4, ::4] // 24).astype(np.uint8).tobytes()
        info.sig_hash = hashlib.md5(q + fg[::4, ::4].tobytes()).hexdigest()[:12]

    return info


def classify_board(img: Image.Image) -> list[list[CellInfo]]:
    arr = np.asarray(img)
    return [[classify_cell(arr, r, c) for c in range(COLS)] for r in range(ROWS)]


def compare_items(a: CellInfo, b: CellInfo) -> tuple[float, float, float]:
    """Return (best_iou, best_mad, color_mean_diff) with O(1) pre-filter + (0,0) fast path."""
    if a.fg_count < 8 or b.fg_count < 8 or a.small is None or b.small is None or a.fg_mask is None or b.fg_mask is None:
        return 0.0, 999.0, 999.0

    # O(1) foreground size & color pre-filter
    ratio = min(a.fg_count, b.fg_count) / max(a.fg_count, b.fg_count)
    if ratio < 0.55:
        return 0.0, 999.0, 999.0
    if a.mean_rgb is None or b.mean_rgb is None or float(np.abs(a.mean_rgb - b.mean_rgb).mean()) > 24.0:
        return 0.0, 999.0, 999.0

    sa, fga = a.small, a.fg_mask
    sb, fgb = b.small, b.fg_mask

    best_iou = 0.0
    best_mad = 999.0
    best_cdiff = 999.0
    best_score = -999.0

    # (0, 0) fast path
    union0 = int((fga | fgb).sum())
    inter_mask0 = fga & fgb
    inter0 = int(inter_mask0.sum())
    if union0 > 0 and inter0 >= 8:
        iou0 = inter0 / union0
        if iou0 < 0.35:
            return 0.0, 999.0, 999.0
        if iou0 >= 0.55:
            mad0 = float(np.abs(sa[inter_mask0] - sb[inter_mask0]).mean())
            cdiff0 = float(np.abs(sa[inter_mask0].mean(axis=0) - sb[inter_mask0].mean(axis=0)).mean())
            if iou0 >= 0.84 and mad0 <= 12.0 and cdiff0 <= 8.0:
                return iou0, mad0, cdiff0
            best_score = iou0 * 100.0 - mad0 - cdiff0 * 0.5
            best_iou, best_mad, best_cdiff = iou0, mad0, cdiff0
    else:
        return 0.0, 999.0, 999.0

    # Shift search only for surviving candidate pairs
    for dy in range(-2, 3):
        for dx in range(-2, 3):
            if dy == 0 and dx == 0:
                continue
            sb_s = np.roll(sb, (dy, dx), axis=(0, 1))
            fgb_s = np.roll(fgb, (dy, dx), axis=(0, 1))
            union = int((fga | fgb_s).sum())
            inter_mask = fga & fgb_s
            inter = int(inter_mask.sum())
            if union == 0 or inter < 8:
                continue
            iou = inter / union
            if iou < 0.55:
                continue
            mad = float(np.abs(sa[inter_mask] - sb_s[inter_mask]).mean())
            cdiff = float(np.abs(sa[inter_mask].mean(axis=0) - sb_s[inter_mask].mean(axis=0)).mean())
            score = iou * 100.0 - mad - cdiff * 0.5
            if score > best_score:
                best_score = score
                best_iou = iou
                best_mad = mad
                best_cdiff = cdiff

    return best_iou, best_mad, best_cdiff


def crate_neighbors_count(board: list[list[CellInfo]], r: int, c: int) -> int:
    cnt = 0
    for dr, dc in ((-1, 0), (1, 0), (0, -1), (0, 1)):
        nr, nc = r + dr, c + dc
        if 0 <= nr < ROWS and 0 <= nc < COLS and board[nr][nc].kind == "CRATE":
            cnt += 1
    return cnt


def detect_ready_order_buttons(img: Image.Image) -> list[tuple[int, int, int, str]]:
    """Detect green delivery buttons on customer trays."""
    arr = np.asarray(img)
    found: list[tuple[int, int, int, str]] = []
    for slot_idx, (x1, y1, x2, y2) in ORDER_SLOTS:
        crop = arr[y1:y2, x1:x2]
        green = (
            (crop[..., 1] > 165)
            & (crop[..., 1].astype(np.int16) - crop[..., 0].astype(np.int16) > 55)
            & (crop[..., 1].astype(np.int16) - crop[..., 2].astype(np.int16) > 70)
        )
        if int(green.sum()) >= 1800:
            ys, xs = np.where(green)
            tx = x1 + int(xs.mean())
            ty = y1 + int(ys.mean())
            sig = hashlib.md5(crop[::4, ::4].tobytes()).hexdigest()[:10]
            found.append((slot_idx, tx, ty, sig))
    return found


def board_summary(board: list[list[CellInfo]]) -> dict[str, int]:
    counts: dict[str, int] = {"EMPTY": 0, "CRATE": 0, "COBWEB": 0, "GENERATOR": 0, "ITEM": 0}
    for row in board:
        for cell in row:
            counts[cell.kind] = counts.get(cell.kind, 0) + 1
    return counts


def find_disjoint_merges(
    board: list[list[CellInfo]],
    non_mergeable: set[tuple[str, str]],
) -> list[tuple[str, CellInfo, CellInfo, float]]:
    """Find best merge actions: single ITEM->COBWEB if available, else disjoint ITEM->ITEM batch."""
    items = [cell for row in board for cell in row if cell.kind == "ITEM"]
    cobwebs = [cell for row in board for cell in row if cell.kind == "COBWEB"]

    # 1. Single ITEM -> COBWEB (unlocks board and breaks adjacent crates)
    best_web: Optional[tuple[float, CellInfo, CellInfo, float]] = None
    for it in items:
        for cw in cobwebs:
            if (it.sig_hash, cw.sig_hash) in non_mergeable:
                continue
            iou, mad, cdiff = compare_items(it, cw)
            if iou >= 0.66 and mad <= 26.0 and cdiff <= 15.0:
                crates = crate_neighbors_count(board, cw.r, cw.c)
                chk_penalty = -35.0 if it.has_checkmark else 0.0
                score = crates * 30.0 + iou * 50.0 - mad - cdiff * 0.5 + chk_penalty
                if best_web is None or score > best_web[0]:
                    best_web = (score, it, cw, mad)

    if best_web is not None:
        _, a, b, mad = best_web
        return [("COBWEB", a, b, mad)]

    # 2. Disjoint ITEM -> ITEM batch (compute each pair once)
    n = len(items)
    if n < 2:
        return []

    adj: list[list[int]] = [[] for _ in range(n)]
    pair_records: list[tuple[float, int, int, float]] = []

    for i in range(n):
        a = items[i]
        for j in range(i + 1, n):
            b = items[j]
            key1 = (min(a.sig_hash, b.sig_hash), max(a.sig_hash, b.sig_hash))
            if key1 in non_mergeable:
                continue
            iou, mad, cdiff = compare_items(a, b)
            if iou >= 0.76 and mad <= 24.0 and cdiff <= 12.0:
                adj[i].append(j)
                adj[j].append(i)
                base_score = iou * 50.0 - mad - cdiff * 0.5
                pair_records.append((base_score, i, j, mad))

    if not pair_records:
        return []

    # Connected components to know exact copy count & checkmark membership
    group_id = [-1] * n
    groups: list[list[int]] = []
    for idx in range(n):
        if group_id[idx] != -1:
            continue
        gid = len(groups)
        stack = [idx]
        comp: list[int] = []
        group_id[idx] = gid
        while stack:
            cur = stack.pop()
            comp.append(cur)
            for nb in adj[cur]:
                if group_id[nb] == -1:
                    group_id[nb] = gid
                    stack.append(nb)
        groups.append(comp)

    group_has_chk = [any(items[idx].has_checkmark for idx in comp) for comp in groups]
    remaining_in_group = [len(comp) for comp in groups]
    empty_cnt = sum(1 for row in board for c in row if c.kind == "EMPTY")

    scored_pairs: list[tuple[float, int, int, float, int]] = []
    for base_score, i, j, mad in pair_records:
        gid = group_id[i]
        has_chk = group_has_chk[gid]
        if has_chk and empty_cnt >= 3 and len(groups[gid]) < 3:
            continue
        chk_penalty = -10.0 if has_chk else 0.0
        scored_pairs.append((base_score + chk_penalty, i, j, mad, gid))

    scored_pairs.sort(key=lambda x: x[0], reverse=True)

    used: set[int] = set()
    batch: list[tuple[str, CellInfo, CellInfo, float]] = []
    for _, i, j, mad, gid in scored_pairs:
        if i in used or j in used:
            continue
        # Ensure at least 1 copy stays unmerged in checkmark groups when empty >= 3
        if group_has_chk[gid] and empty_cnt >= 3 and remaining_in_group[gid] < 3:
            continue
        used.add(i)
        used.add(j)
        remaining_in_group[gid] -= 1  # 2 items merge into 1 item
        batch.append(("ITEM", items[i], items[j], mad))

    return batch


def find_best_merge(
    board: list[list[CellInfo]],
    non_mergeable: set[tuple[str, str]],
) -> Optional[tuple[str, CellInfo, CellInfo, float]]:
    """Return single highest-priority merge (used by --scan)."""
    merges = find_disjoint_merges(board, non_mergeable)
    return merges[0] if merges else None


class MergeBot:
    """Orchestrates safe, fast Merge-2 grinding on the connected device."""

    def __init__(
        self,
        backend: BackendType,
        logger: logging.Logger,
        *,
        speed: SpeedProfile,
        max_actions: int = 300,
        dry_run: bool = False,
        scan_only: bool = False,
    ) -> None:
        self.backend = backend
        self.log = logger
        self.speed = speed
        self.max_actions = max_actions
        self.dry_run = dry_run
        self.scan_only = scan_only
        self.is_scrcpy = isinstance(backend, ScrcpyClient)

        self.non_mergeable: set[tuple[str, str]] = set()
        self.ignored_order_sigs: set[str] = set()
        self.gen_robin: int = 0

        self.actions_done = 0
        self.merges_done = 0
        self.webs_unlocked = 0
        self.taps_done = 0
        self.orders_delivered = 0

    def _get_frame(self, wait_fresh: bool = False) -> Image.Image:
        return self.backend.get_frame(wait_fresh=wait_fresh, timeout=3.0)

    def _abort_if_unsafe(self, img: Image.Image, context: str) -> None:
        ok, reason = is_merge_screen(img)
        if not ok:
            abort_path = BASE_DIR / "last_merge_abort.png"
            img.save(abort_path)
            raise RuntimeError(f"Dừng an toàn ({context}): {reason} [đã lưu {abort_path.name}]")

    def _swipe(self, ax: int, ay: int, bx: int, by: int) -> None:
        if isinstance(self.backend, ScrcpyClient):
            self.backend.swipe(
                ax,
                ay,
                bx,
                by,
                duration_ms=self.speed.swipe_ms,
                steps=self.speed.swipe_steps,
                end_hold_ms=self.speed.swipe_end_hold_ms,
            )
        else:
            self.backend.swipe(
                ax,
                ay,
                bx,
                by,
                duration_ms=self.speed.swipe_ms,
                steps=self.speed.swipe_steps,
            )

    def print_scan(self, img: Image.Image) -> None:
        board = classify_board(img)
        counts = board_summary(board)
        self.log.info(
            "Trạng thái bảng 9x7: EMPTY=%d | ITEM=%d | COBWEB=%d | GENERATOR=%d | CRATE=%d",
            counts["EMPTY"],
            counts["ITEM"],
            counts["COBWEB"],
            counts["GENERATOR"],
            counts["CRATE"],
        )
        short = {"EMPTY": ".", "CRATE": "#", "COBWEB": "W", "GENERATOR": "G", "ITEM": "I"}
        for r in range(ROWS):
            line = " ".join(
                (short[c.kind] + ("*" if c.has_checkmark else ("s" if c.is_selected else " ")))
                for c in board[r]
            )
            self.log.info("  R%d: %s", r, line)
        merges = find_disjoint_merges(board, self.non_mergeable)
        if merges:
            for kind, a, b, mad in merges:
                self.log.info(
                    "Gợi ý hợp nhất [%s]: (%d,%d) -> (%d,%d) (MAD=%.1f)",
                    kind,
                    a.r,
                    a.c,
                    b.r,
                    b.c,
                    mad,
                )
        else:
            self.log.info("Không có cặp hợp nhất nào trên bảng.")

    def run(self) -> int:
        t_start = time.perf_counter()
        img = self._get_frame(wait_fresh=False)
        self._abort_if_unsafe(img, "khởi động")

        if self.scan_only:
            self.print_scan(img)
            return 0

        no_spawn_streak = 0
        consecutive_failed_merges = 0
        cached_img: Optional[Image.Image] = img
        cached_board: Optional[list[list[CellInfo]]] = None

        while self.actions_done < self.max_actions:
            img = cached_img if cached_img is not None else self._get_frame(wait_fresh=False)
            cached_img = None
            self._abort_if_unsafe(img, "trước lượt")

            # 1. Deliver ready orders if green delivery button appears
            orders = [o for o in detect_ready_order_buttons(img) if o[3] not in self.ignored_order_sigs]
            if orders:
                slot_idx, tx, ty, sig = orders[0]
                self.log.info("[Giao Đơn #%d] Bấm nút xanh tại (%d, %d)", slot_idx + 1, tx, ty)
                if self.dry_run:
                    self.actions_done += 1
                    continue
                self.backend.tap(tx, ty)
                time.sleep(self.speed.deliver_sleep_sec if self.is_scrcpy else 0.60)
                after = self._get_frame(wait_fresh=True)
                self._abort_if_unsafe(after, "sau giao đơn")
                still_there = any(o[3] == sig for o in detect_ready_order_buttons(after))
                if still_there:
                    self.ignored_order_sigs.add(sig)
                else:
                    self.orders_delivered += 1
                    self.ignored_order_sigs.clear()
                self.actions_done += 1
                cached_img = after
                cached_board = None
                continue

            board = cached_board if cached_board is not None else classify_board(img)
            cached_board = None
            counts = board_summary(board)

            # 2. Try batch of disjoint merges (single COBWEB or multi ITEM->ITEM)
            merges = find_disjoint_merges(board, self.non_mergeable)
            if merges:
                # Cap batch by remaining action budget
                budget = max(1, self.max_actions - self.actions_done)
                merges = merges[:budget]

                if self.dry_run:
                    for m_kind, a, b, mad in merges:
                        self.log.info("[DRY-RUN %s] (%d,%d)->(%d,%d) MAD=%.1f", m_kind, a.r, a.c, b.r, b.c, mad)
                    self.actions_done += len(merges)
                    break

                seq_before = self.backend.frame_seq
                for idx_m, (m_kind, a, b, mad) in enumerate(merges):
                    ax, ay = cell_center(a.r, a.c)
                    bx, by = cell_center(b.r, b.c)
                    self.log.info(
                        "[Hợp Nhất %s] (%d,%d)->(%d,%d) MAD=%.1f | Trống=%d",
                        m_kind,
                        a.r,
                        a.c,
                        b.r,
                        b.c,
                        mad,
                        counts["EMPTY"],
                    )
                    self._swipe(ax, ay, bx, by)
                    if idx_m + 1 < len(merges):
                        time.sleep(self.speed.inter_swipe_sec if self.is_scrcpy else 0.25)

                src_coords = [(a.r, a.c) for _, a, _, _ in merges]
                if isinstance(self.backend, ScrcpyClient):
                    def _all_src_empty(im: Image.Image) -> bool:
                        arr = np.asarray(im)
                        return all(classify_cell(arr, rr, cc).kind == "EMPTY" for rr, cc in src_coords)

                    self.backend.wait_until(
                        _all_src_empty,
                        timeout=self.speed.merge_wait_timeout,
                        min_seq=seq_before,
                    )
                    if self.speed.merge_settle_sec > 0:
                        time.sleep(self.speed.merge_settle_sec)
                    after = self._get_frame(wait_fresh=False)
                else:
                    time.sleep(0.55)
                    after = self._get_frame(wait_fresh=True)

                self._abort_if_unsafe(after, "sau hợp nhất")
                after_board = classify_board(after)

                for m_kind, a, b, _ in merges:
                    src_after = after_board[a.r][a.c]
                    if src_after.kind == "EMPTY":
                        self.merges_done += 1
                        if m_kind == "COBWEB":
                            self.webs_unlocked += 1
                        consecutive_failed_merges = 0
                        self.ignored_order_sigs.clear()
                    else:
                        if len(merges) == 1:
                            if m_kind == "COBWEB":
                                self.non_mergeable.add((a.sig_hash, b.sig_hash))
                            else:
                                self.non_mergeable.add((min(a.sig_hash, b.sig_hash), max(a.sig_hash, b.sig_hash)))
                            consecutive_failed_merges += 1
                            self.log.warning(
                                "  Cặp (%d,%d)->(%d,%d) không gộp được — đã ghi vào danh sách bỏ qua.",
                                a.r,
                                a.c,
                                b.r,
                                b.c,
                            )
                        else:
                            self.log.debug(
                                "  Cặp (%d,%d)->(%d,%d) trong batch chưa kịp nhận kéo — sẽ thử lại.",
                                a.r,
                                a.c,
                                b.r,
                                b.c,
                            )
                    self.actions_done += 1

                if consecutive_failed_merges >= 8:
                    self.log.warning("Quá nhiều lần gộp không đổi liên tiếp — dừng kiểm tra.")
                    break

                cached_img = after
                cached_board = after_board
                continue

            # 3. Tap active generator if board has space (with 2-retry sparkle guard)
            generators = [cell for row in board for cell in row if cell.kind == "GENERATOR"]
            if not generators:
                for _ in range(2):
                    time.sleep(0.35)
                    retry_img = self._get_frame(wait_fresh=True)
                    self._abort_if_unsafe(retry_img, "kiểm tra máy tạo")
                    retry_board = classify_board(retry_img)
                    generators = [cell for row in retry_board for cell in row if cell.kind == "GENERATOR"]
                    if generators:
                        board = retry_board
                        counts = board_summary(board)
                        break
                if not generators:
                    self.log.info("Không còn máy tạo vật phẩm hoạt động (đang hồi hoặc hết) — dừng sạch.")
                    break

            if counts["EMPTY"] < 2:
                self.log.info("Bảng chỉ còn %d ô trống và không còn cặp gộp — dừng sạch.", counts["EMPTY"])
                break

            gen = generators[self.gen_robin % len(generators)]
            self.gen_robin += 1
            gx, gy = cell_center(gen.r, gen.c)
            if counts["EMPTY"] >= 4:
                burst = min(self.speed.max_burst, max(1, counts["EMPTY"] - 2))
            else:
                burst = min(3, counts["EMPTY"] - 1)
            burst = min(burst, max(1, self.max_actions - self.actions_done))

            self.log.info(
                "[Sinh Đồ] Máy (%d,%d) selected=%s burst=%d | Trống=%d",
                gen.r,
                gen.c,
                gen.is_selected,
                burst,
                counts["EMPTY"],
            )
            if self.dry_run:
                self.actions_done += 1
                break

            # Select first if not currently selected
            if not gen.is_selected:
                self.backend.tap(gx, gy)
                time.sleep(self.speed.select_gap_sec if self.is_scrcpy else 0.35)
                sel_frame = self._get_frame(wait_fresh=False)
                self._abort_if_unsafe(sel_frame, "chọn máy tạo")

            tap_gap = self.speed.tap_gap_sec if self.is_scrcpy else 0.40
            gen_missing_streak = 0
            for _ in range(burst):
                self.backend.tap(gx, gy)
                self.taps_done += 1
                self.actions_done += 1
                time.sleep(tap_gap)
                frame = self._get_frame(wait_fresh=False)
                self._abort_if_unsafe(frame, "trong lượt sinh đồ")
                if classify_cell(np.asarray(frame), gen.r, gen.c).kind != "GENERATOR":
                    gen_missing_streak += 1
                    if gen_missing_streak >= 2:
                        self.log.info("  Máy (%d,%d) vừa mất tia sét giữa lượt — dừng bấm ngay.", gen.r, gen.c)
                        break
                else:
                    gen_missing_streak = 0

            time.sleep(self.speed.burst_settle_sec if self.is_scrcpy else 0.35)
            after = self._get_frame(wait_fresh=True)
            self._abort_if_unsafe(after, "sau sinh đồ")
            after_board = classify_board(after)
            after_empty = board_summary(after_board)["EMPTY"]
            if after_empty >= counts["EMPTY"]:
                no_spawn_streak += 1
                self.log.warning("  Máy (%d,%d) không sinh thêm đồ (hết thể lực hoặc hồi chiêu).", gen.r, gen.c)
                if no_spawn_streak >= max(2, len(generators)):
                    self.log.info("Các máy tạo không thể sinh thêm đồ — dừng sạch.")
                    break
            else:
                no_spawn_streak = 0

            cached_img = after
            cached_board = after_board

        elapsed = max(0.01, time.perf_counter() - t_start)
        self.log.info(
            "=== Tổng kết [%s]: %d hành động trong %.2fs (%.1f act/s) | %d gộp (%d mở mạng nhện) | %d bấm máy | %d đơn giao ===",
            self.speed.name,
            self.actions_done,
            elapsed,
            self.actions_done / elapsed,
            self.merges_done,
            self.webs_unlocked,
            self.taps_done,
            self.orders_delivered,
        )
        return 0


def build_backend(
    config: dict[str, Any],
    device_override: Optional[str],
    backend_override: Optional[str],
    speed: SpeedProfile,
) -> BackendType:
    preferred = device_override or config.get("fallback_device") or config.get("device", "58334192")
    fallback = config.get("fallback_device")
    adb = ADBClient(
        device=preferred,
        fallback_device=fallback,
        tap_delay_sec=float(config.get("adb_tap_delay_sec", 0.5)),
    )
    chosen = (backend_override or config.get("backend", "scrcpy")).lower()
    if chosen == "scrcpy":
        sc_cfg = config.get("scrcpy", {})
        cfg_fps = int(sc_cfg.get("max_fps", 15))
        max_fps = max(cfg_fps, speed.max_fps)
        return ScrcpyClient(
            adb,
            port=int(sc_cfg.get("port", 27183)),
            max_fps=max_fps,
            bit_rate=int(sc_cfg.get("bit_rate", 2_000_000)),
            stay_awake=bool(sc_cfg.get("stay_awake", True)),
            tap_hold_ms=min(int(config.get("tap_hold_ms", 25)), 20) if speed.name != "normal" else int(config.get("tap_hold_ms", 25)),
        )
    if chosen == "adb":
        return adb
    raise ValueError(f"Backend không hợp lệ: {chosen}")


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Auto Merge-2 ('Hợp nhất') tốc độ cao cho Thế Giới Nước Sinh Tồn")
    p.add_argument("--device", type=str, default=None, help="Serial/IP thiết bị ADB (mặc định ưu tiên USB/config)")
    p.add_argument("--backend", choices=["scrcpy", "adb"], default=None, help="Backend điều khiển")
    p.add_argument("--speed", choices=["normal", "fast", "turbo"], default="turbo", help="Mức tốc độ chạy (mặc định: turbo)")
    p.add_argument("--scan", action="store_true", help="Chỉ quét và in trạng thái bảng 9x7")
    p.add_argument("--dry-run", action="store_true", help="Mô phỏng bước tiếp theo, không chạm màn hình")
    p.add_argument("--max-actions", type=int, default=300, help="Số hành động tối đa mỗi lần chạy")
    p.add_argument("--config", type=Path, default=DEFAULT_CONFIG_PATH, help="Đường dẫn file config.json")
    p.add_argument("--verbose", action="store_true", help="Log chi tiết")
    return p.parse_args()


def main() -> int:
    args = parse_args()
    log = setup_logging(verbose=args.verbose)
    config = json.loads(args.config.read_text(encoding="utf-8")) if args.config.is_file() else {}
    speed = SPEED_PROFILES[args.speed]
    backend = build_backend(config, args.device, args.backend, speed)

    try:
        with backend:
            serial = backend.adb.serial if isinstance(backend, ScrcpyClient) else backend.serial
            log.info(
                "Đã kết nối %s (%s) | speed=%s",
                "scrcpy" if isinstance(backend, ScrcpyClient) else "adb",
                serial,
                speed.name,
            )
            bot = MergeBot(
                backend,
                log,
                speed=speed,
                max_actions=args.max_actions,
                dry_run=args.dry_run,
                scan_only=args.scan,
            )
            return bot.run()
    except KeyboardInterrupt:
        log.info("Đã dừng theo Ctrl+C.")
        return 0
    except (ADBError, RuntimeError, FileNotFoundError) as exc:
        log.error("%s", exc)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
