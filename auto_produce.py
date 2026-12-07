"""High-speed auto-production bot for Thế Giới Nước Sinh Tồn (scrcpy + ADB fallback)."""

from __future__ import annotations

import argparse
import json
import logging
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Optional, Union

from PIL import Image

from adb_client import ADBClient, ADBError
from scrcpy_client import ScrcpyClient
import vision

BASE_DIR = Path(__file__).resolve().parent
DEFAULT_CONFIG_PATH = BASE_DIR / "config.json"

BackendType = Union[ScrcpyClient, ADBClient]


def setup_logging(verbose: bool = False) -> logging.Logger:
    log = logging.getLogger("auto_produce")
    log.setLevel(logging.DEBUG if verbose else logging.INFO)
    log.handlers.clear()

    fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", datefmt="%H:%M:%S")
    stream_handler = logging.StreamHandler(sys.stdout)
    stream_handler.setFormatter(fmt)
    log.addHandler(stream_handler)

    file_handler = logging.FileHandler(BASE_DIR / "production.log", encoding="utf-8")
    file_handler.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] %(message)s"))
    log.addHandler(file_handler)
    return log


def load_config(path: Path) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


@dataclass
class FactoryReport:
    index: int
    name: str
    occupied_before: int
    empty_before: int
    unlocked_count: int
    recipes: list[vision.RecipeInfo] = field(default_factory=list)
    queued_items: int = 0
    collected_tray: bool = False
    skipped_reason: str = ""


class ProductionController:
    """Orchestrates scanning and safely filling production queues across all factories."""

    def __init__(
        self,
        backend: BackendType,
        config: dict[str, Any],
        logger: logging.Logger,
        *,
        dry_run: bool = False,
        scan_only: bool = False,
    ) -> None:
        self.backend = backend
        self.config = config
        self.log = logger
        self.dry_run = dry_run
        self.scan_only = scan_only
        self.is_scrcpy = isinstance(backend, ScrcpyClient)

    def _get_frame(self, wait_fresh: bool = False) -> Image.Image:
        return self.backend.get_frame(wait_fresh=wait_fresh, timeout=3.0)

    def _tap_and_wait_change(
        self,
        x: int,
        y: int,
        predicate: Callable[[Image.Image], bool],
        *,
        timeout: float,
        settle_sec: float = 0.08,
    ) -> tuple[bool, Image.Image]:
        seq_before = self.backend.frame_seq
        self.backend.tap(x, y)
        if isinstance(self.backend, ScrcpyClient):
            ok, img = self.backend.wait_until(predicate, timeout=timeout, min_seq=seq_before)
            if ok and settle_sec > 0:
                time.sleep(settle_sec)
                img = self.backend.get_frame(wait_fresh=False, timeout=1.0)
            return ok, img
        # ADB fallback path
        time.sleep(max(0.25, settle_sec))
        img = self.backend.get_frame(wait_fresh=True, timeout=5.0)
        return predicate(img), img

    def _switch_next_factory(self, current_title: Image.Image) -> Image.Image:
        timeout = float(self.config.get("switch_wait_timeout_sec", 1.8))
        settle = 0.10 if self.is_scrcpy else float(self.config.get("adb_switch_delay_sec", 0.9))
        _, img = self._tap_and_wait_change(
            *vision.NEXT_FACTORY_BTN,
            lambda im: vision.mean_image_diff(current_title, vision.get_title_crop(im))
            > vision.TITLE_CHANGED_DIFF_THRESHOLD,
            timeout=timeout,
            settle_sec=settle,
        )
        return img

    def _select_recipe_slot(
        self,
        slot_idx: int,
        current_img: Image.Image,
        current_selected: int,
    ) -> Image.Image:
        if slot_idx == current_selected:
            return current_img
        x, y = vision.recipe_slot_center(slot_idx)
        prev_detail = vision.get_detail_crop(current_img)
        timeout = float(self.config.get("tap_wait_timeout_sec", 1.2))
        settle = 0.06 if self.is_scrcpy else 0.25
        _, img = self._tap_and_wait_change(
            x,
            y,
            lambda im: vision.mean_image_diff(prev_detail, vision.get_detail_crop(im)) > 5.0,
            timeout=timeout,
            settle_sec=settle,
        )
        return img

    def _inspect_recipes(
        self,
        img: Image.Image,
        unlocked_slots: list[int],
    ) -> tuple[list[vision.RecipeInfo], int, Image.Image]:
        """Inspect stock & material sufficiency for every unlocked recipe in this factory."""
        recipes: list[vision.RecipeInfo] = []
        selected_slot = vision.get_selected_recipe_slot(img, unlocked_slots)

        # Inspect currently selected slot first (0 taps), then remaining unlocked slots
        ordered_slots = [selected_slot] + [s for s in unlocked_slots if s != selected_slot]
        by_slot: dict[int, vision.RecipeInfo] = {}
        for idx in ordered_slots:
            if idx != selected_slot:
                img = self._select_recipe_slot(idx, img, selected_slot)
                selected_slot = idx
            if not vision.is_factory_screen(img):
                raise RuntimeError("Màn hình đã thoát khỏi giao diện xưởng trong lúc quét công thức.")
            stock, cap = vision.read_selected_stock(img)
            missing = vision.has_red_missing_material(img)
            by_slot[idx] = vision.RecipeInfo(
                slot_idx=idx,
                stock=stock,
                cap=cap,
                missing_materials=missing,
            )
        recipes = [by_slot[idx] for idx in unlocked_slots]
        return recipes, selected_slot, img

    def _pick_next_recipe(
        self,
        factory_index: int,
        recipes: list[vision.RecipeInfo],
        virtual_stock: dict[int, int],
        target_stock: int,
    ) -> Optional[vision.RecipeInfo]:
        overrides = self.config.get("factory_overrides", {})
        preferred_map: dict[str, list[int]] = overrides.get("preferred_slots", {})
        preferred_order = preferred_map.get(str(factory_index), [])

        eligible: list[vision.RecipeInfo] = []
        for r in recipes:
            if r.missing_materials:
                continue
            if r.stock is None:
                continue
            cap_limit = min(target_stock, r.cap if r.cap is not None else target_stock)
            if virtual_stock[r.slot_idx] >= cap_limit:
                continue
            eligible.append(r)

        if not eligible:
            return None

        if preferred_order:
            for pref_slot in preferred_order:
                for r in eligible:
                    if r.slot_idx == pref_slot:
                        return r

        # Default balanced strategy: pick recipe with lowest (stock + queued)
        return min(eligible, key=lambda r: (virtual_stock[r.slot_idx], r.slot_idx))

    def _collect_tray_if_ready(self, img: Image.Image, factory_name: str) -> tuple[bool, Image.Image]:
        """Tap 'Có thể nhận' above the factory panel if finished items are waiting."""
        if not vision.has_collectible_items(img):
            return False, img
        if self.scan_only or self.dry_run:
            return True, img
        timeout = float(self.config.get("tap_wait_timeout_sec", 1.2))
        settle = 0.25 if self.is_scrcpy else 0.35
        _, img = self._tap_and_wait_change(
            *vision.COLLECT_TRAY_BTN,
            lambda im: not vision.has_collectible_items(im),
            timeout=timeout,
            settle_sec=settle,
        )
        self.log.debug("  [THU HOẠCH] Đã thu vật phẩm hoàn thành tại %s.", factory_name)
        return True, img

    def _process_factory(self, index: int, img: Image.Image) -> tuple[FactoryReport, Image.Image]:
        name = vision.identify_factory(img) or f"Nhà Máy #{index + 1}"
        collected_init, img = self._collect_tray_if_ready(img, name)
        queue = vision.get_queue_status(img)
        unlocked = vision.get_unlocked_recipes(img)

        report = FactoryReport(
            index=index,
            name=name,
            occupied_before=queue.occupied,
            empty_before=queue.empty,
            unlocked_count=len(unlocked),
            collected_tray=collected_init,
        )

        disabled = set(self.config.get("factory_overrides", {}).get("disabled_indices", []))
        if index in disabled:
            report.skipped_reason = "đã tắt trong config"
            return report, img

        if not unlocked:
            report.skipped_reason = "không có công thức mở khóa"
            return report, img

        # In scan-only mode, inspect all unlocked recipes for full visibility
        if not self.scan_only and queue.empty == 0:
            stock, cap = vision.read_selected_stock(img)
            missing = vision.has_red_missing_material(img)
            report.recipes = [vision.RecipeInfo(unlocked[0], stock, cap, missing)]
            report.skipped_reason = "hàng chờ đã đầy (6/6)"
            return report, img

        recipes, selected_slot, img = self._inspect_recipes(img, unlocked)
        report.recipes = recipes

        if self.scan_only:
            return report, img

        target_overrides: dict[str, int] = self.config.get("factory_overrides", {}).get(
            "target_stock_by_index", {}
        )
        target_stock = int(
            target_overrides.get(str(index), self.config.get("default_target_stock", 45))
        )
        max_cap = int(self.config.get("max_stock_cap", 50))
        target_stock = min(target_stock, max_cap)
        max_crafts_visit = int(self.config.get("max_crafts_per_factory_visit", 12))

        virtual_stock = {r.slot_idx: (r.stock if r.stock is not None else max_cap) for r in recipes}
        empty_remaining = queue.empty
        verify_queue = bool(self.config.get("safety", {}).get("verify_queue_after_tap", True))
        instant_since_collect = 0

        while empty_remaining > 0 and report.queued_items < max_crafts_visit:
            chosen = self._pick_next_recipe(index, recipes, virtual_stock, target_stock)
            if chosen is None:
                if report.queued_items == 0:
                    if all(r.missing_materials for r in recipes):
                        report.skipped_reason = "thiếu nguyên liệu (chặn an toàn chữ đỏ)"
                    else:
                        report.skipped_reason = f"đã đạt ngưỡng tồn kho ({target_stock})"
                break

            if chosen.slot_idx != selected_slot:
                img = self._select_recipe_slot(chosen.slot_idx, img, selected_slot)
                selected_slot = chosen.slot_idx

            # Re-verify safety guards immediately before tapping Produce
            if not vision.is_factory_screen(img):
                raise RuntimeError("Phát hiện màn hình lạ trước khi bấm Sản Xuất — dừng khẩn cấp!")
            if vision.has_red_missing_material(img):
                chosen.missing_materials = True
                self.log.info(
                    "  [CHẶN AN TOÀN] %s ô #%d thiếu nguyên liệu (chữ đỏ) — bỏ qua.",
                    name,
                    chosen.slot_idx + 1,
                )
                continue

            cur_stock, cur_cap = vision.read_selected_stock(img)
            if cur_stock is not None and cur_cap is not None and cur_stock >= min(target_stock, cur_cap):
                virtual_stock[chosen.slot_idx] = cur_stock
                continue

            if self.dry_run:
                self.log.info(
                    "  [DRY-RUN] Sẽ bấm Sản Xuất: %s (ô #%d, kho=%s/%s)",
                    name,
                    chosen.slot_idx + 1,
                    chosen.stock,
                    chosen.cap,
                )
                virtual_stock[chosen.slot_idx] += 1
                empty_remaining -= 1
                report.queued_items += 1
                continue

            q_before = vision.get_queue_status(img)
            if q_before.empty == 0:
                break
            stock_before = cur_stock
            had_tray_before = vision.has_collectible_items(img)

            def _craft_progressed(im: Image.Image) -> bool:
                if vision.get_queue_status(im).occupied > q_before.occupied:
                    return True
                st_now, _ = vision.read_selected_stock(im)
                if stock_before is not None and st_now is not None and st_now > stock_before:
                    return True
                if not had_tray_before and vision.has_collectible_items(im):
                    return True
                return False

            timeout = float(self.config.get("tap_wait_timeout_sec", 1.2))
            settle = 0.12 if self.is_scrcpy else 0.35
            _, img = self._tap_and_wait_change(
                *vision.PRODUCE_BTN,
                _craft_progressed,
                timeout=timeout,
                settle_sec=settle,
            )

            if not vision.is_factory_screen(img):
                settled = False
                for _ in range(4):
                    time.sleep(0.15)
                    img = self._get_frame(wait_fresh=False)
                    if vision.is_factory_screen(img):
                        settled = True
                        break
                if not settled:
                    img.save(BASE_DIR / "last_abort.png")
                    raise RuntimeError(
                        "Phát hiện popup/màn hình lạ ngay sau khi bấm Sản Xuất (đã lưu last_abort.png) — dừng an toàn để tránh tiêu Kim Cương!"
                    )

            q_after = vision.get_queue_status(img)
            stock_after, _ = vision.read_selected_stock(img)
            queue_increased = q_after.occupied > q_before.occupied
            instant_crafted = (
                (stock_before is not None and stock_after is not None and stock_after > stock_before)
                or (not had_tray_before and vision.has_collectible_items(img))
            )

            if verify_queue and not (queue_increased or instant_crafted):
                # If pickup tray was full, collect once and retry before giving up
                if vision.has_collectible_items(img):
                    collected_mid, img = self._collect_tray_if_ready(img, name)
                    report.collected_tray = report.collected_tray or collected_mid
                    empty_remaining = vision.get_queue_status(img).empty
                    continue
                self.log.warning(
                    "  [CẢNH BÁO] %s ô #%d không tăng hàng chờ/tồn kho sau khi bấm — bỏ qua ô này.",
                    name,
                    chosen.slot_idx + 1,
                )
                chosen.missing_materials = True
                continue

            report.queued_items += 1
            if instant_crafted and not queue_increased:
                # Item finished immediately due to Hero Speed-Up buff
                if stock_after is not None:
                    virtual_stock[chosen.slot_idx] = stock_after
                    chosen.stock = stock_after
                else:
                    virtual_stock[chosen.slot_idx] += 1
                instant_since_collect += 1
                if instant_since_collect >= 4 and vision.has_collectible_items(img):
                    collected_mid, img = self._collect_tray_if_ready(img, name)
                    report.collected_tray = report.collected_tray or collected_mid
                    instant_since_collect = 0
            else:
                virtual_stock[chosen.slot_idx] += 1

            empty_remaining = vision.get_queue_status(img).empty

            # Re-check red missing-material state right away from post-tap frame
            if vision.has_red_missing_material(img):
                chosen.missing_materials = True

        # Collect any newly instant-crafted items before leaving so downstream factories can use them immediately
        if not self.dry_run and vision.has_collectible_items(img):
            collected_end, img = self._collect_tray_if_ready(img, name)
            report.collected_tray = report.collected_tray or collected_end

        return report, img

    def run_cycle(self) -> list[FactoryReport]:
        """Run one complete pass through all production factories via the '>' button."""
        t0 = time.perf_counter()
        img = self._get_frame(wait_fresh=False)
        if not vision.is_factory_screen(img):
            raise RuntimeError(
                "Điện thoại hiện KHÔNG ở giao diện Xưởng Sản Xuất. "
                "Hãy mở bất kỳ 1 nhà máy nào trong game rồi chạy lại!"
            )

        max_factories = int(self.config.get("safety", {}).get("max_factories_per_cycle", 20))
        first_title = vision.get_title_crop(img)
        reports: list[FactoryReport] = []

        for idx in range(max_factories):
            if idx > 0:
                cur_title = vision.get_title_crop(img)
                if vision.titles_are_same(first_title, cur_title):
                    break

            report, img = self._process_factory(idx, img)
            reports.append(report)

            recipes_desc = ", ".join(
                f"ô{r.slot_idx + 1}:{r.stock}/{r.cap}{'[ĐỎ]' if r.missing_materials else ''}"
                for r in report.recipes
            )
            action_str = (
                f"+{report.queued_items} sản xuất"
                if report.queued_items > 0
                else (report.skipped_reason or "quét xong")
            )
            if report.collected_tray:
                action_str = f"[thu hoạch] {action_str}"
            self.log.info(
                "[%02d] %-30s | Hàng chờ: %d/6 | %s | %s",
                idx + 1,
                report.name,
                report.occupied_before,
                recipes_desc,
                action_str,
            )

            cur_title = vision.get_title_crop(img)
            img = self._switch_next_factory(cur_title)
            if not vision.is_factory_screen(img):
                raise RuntimeError("Màn hình rời khỏi giao diện xưởng khi chuyển nhà máy — dừng an toàn!")

        elapsed = time.perf_counter() - t0
        total_queued = sum(r.queued_items for r in reports)
        mode_tag = "SCAN" if self.scan_only else ("DRY-RUN" if self.dry_run else "RUN")
        self.log.info(
            "=== Hoàn tất vòng [%s]: %d nhà máy | +%d vật phẩm | Thời gian: %.2fs ===",
            mode_tag,
            len(reports),
            total_queued,
            elapsed,
        )
        return reports


def build_backend(config: dict[str, Any], backend_override: Optional[str]) -> BackendType:
    adb = ADBClient(
        device=config.get("device", "192.168.0.102:5555"),
        fallback_device=config.get("fallback_device"),
        tap_delay_sec=float(config.get("adb_tap_delay_sec", 0.7)),
    )
    chosen = (backend_override or config.get("backend", "scrcpy")).lower()
    if chosen == "scrcpy":
        sc_cfg = config.get("scrcpy", {})
        return ScrcpyClient(
            adb,
            port=int(sc_cfg.get("port", 27183)),
            max_fps=int(sc_cfg.get("max_fps", 15)),
            bit_rate=int(sc_cfg.get("bit_rate", 2_000_000)),
            stay_awake=bool(sc_cfg.get("stay_awake", True)),
            tap_hold_ms=int(config.get("tap_hold_ms", 25)),
        )
    if chosen == "adb":
        return adb
    raise ValueError(f"Backend không hợp lệ: {chosen}")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Tự động sản xuất tốc độ cao cho Thế Giới Nước Sinh Tồn (scrcpy / ADB)"
    )
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--scan", action="store_true", help="Chỉ quét và in trạng thái các nhà máy")
    mode.add_argument("--dry-run", action="store_true", help="Mô phỏng chọn món, không bấm Sản Xuất")
    mode.add_argument("--once", action="store_true", help="Chạy 1 vòng sản xuất cho toàn bộ nhà máy")
    mode.add_argument("--loop", action="store_true", help="Chạy lặp liên tục theo chu kỳ")

    parser.add_argument("--interval", type=int, default=None, help="Số giây nghỉ giữa mỗi vòng (--loop)")
    parser.add_argument("--target-stock", type=int, default=None, help="Ghi đè ngưỡng tồn kho mục tiêu")
    parser.add_argument("--backend", choices=["scrcpy", "adb"], default=None, help="Chọn backend điều khiển")
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG_PATH, help="Đường dẫn file config.json")
    parser.add_argument("--verbose", action="store_true", help="Hiển thị log chi tiết")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    log = setup_logging(verbose=args.verbose)
    config = load_config(args.config)

    if args.target_stock is not None:
        config["default_target_stock"] = args.target_stock
    interval = args.interval if args.interval is not None else int(config.get("loop_interval_sec", 120))

    backend = build_backend(config, args.backend)
    try:
        with backend:
            log.info(
                "Đã kết nối backend=%s (thiết bị=%s)",
                "scrcpy" if isinstance(backend, ScrcpyClient) else "adb",
                backend.adb.serial if isinstance(backend, ScrcpyClient) else backend.serial,
            )
            controller = ProductionController(
                backend,
                config,
                log,
                dry_run=args.dry_run,
                scan_only=args.scan,
            )
            if args.loop:
                cycle_num = 0
                while True:
                    cycle_num += 1
                    log.info("--- Bắt đầu chu kỳ #%d ---", cycle_num)
                    controller.run_cycle()
                    log.info("Nghỉ %d giây trước chu kỳ tiếp theo (Ctrl+C để dừng)...", interval)
                    time.sleep(interval)
            else:
                controller.run_cycle()
        return 0
    except KeyboardInterrupt:
        log.info("Đã nhận Ctrl+C — dừng sạch và đóng kết nối.")
        return 0
    except (ADBError, RuntimeError, FileNotFoundError) as exc:
        log.error("Dừng an toàn: %s", exc)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
