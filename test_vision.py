"""Offline unit tests for vision.py using real captured frames."""

from __future__ import annotations

import unittest
from pathlib import Path

from PIL import Image

import vision

SCRATCH_ROOT = Path(
    r"C:\Users\hungs\.gemini\antigravity\brain\4ac1a402-b7e8-4590-abbc-d18b6f5edb00\scratch"
)
FULL_DIR = SCRATCH_ROOT / "full_factories"
METAL_PNG = SCRATCH_ROOT / "metal_factory.png"


class TestVisionCalibration(unittest.TestCase):
    @unittest.skipUnless(FULL_DIR.is_dir(), "Calibration frames not found")
    def test_all_10_factories_recognized(self) -> None:
        expected = [
            # (file, expected_name, occupied, unlocked_cnt, stock, cap, missing_red)
            ("f00.png", "Nhà Máy Tuyển Chọn Hạt Giống", 0, 1, 26, 50, False),
            ("f01.png", "Nhà Máy Khai Thác Nước", 0, 2, 1, 50, False),
            ("f02.png", "Nhà Máy Chế Biến Cá", 4, 3, 27, 50, False),
            ("f03.png", "Xưởng Nội Thất", 4, 1, 6, 50, False),
            ("f04.png", "Xây Dựng Nhà Máy Nguyên Liệu", 4, 3, 39, 50, False),
            ("f05.png", "Nhà Máy Vật Liệu Xây Dựng", 0, 2, 46, 50, False),
            ("f06.png", "Nhà Máy Kim Loại", 0, 1, 8, 50, True),
            ("f07.png", "Nhà Bếp Hải Sản", 1, 3, 8, 50, False),
            ("f08.png", "Xưởng May", 0, 2, 19, 50, False),
            ("f09.png", "Nhà Máy Vật Tư Hàng Ngày", 5, 2, 9, 50, False),
        ]
        for fname, name, occ, unlocked_cnt, stock, cap, red in expected:
            with self.subTest(frame=fname):
                im = Image.open(FULL_DIR / fname).convert("RGB")
                self.assertTrue(vision.is_factory_screen(im))
                self.assertEqual(vision.identify_factory(im), name)
                q = vision.get_queue_status(im)
                self.assertEqual(q.occupied, occ)
                self.assertEqual(q.empty, 6 - occ)
                self.assertEqual(len(vision.get_unlocked_recipes(im)), unlocked_cnt)
                self.assertEqual(vision.read_selected_stock(im), (stock, cap))
                self.assertEqual(vision.has_red_missing_material(im), red)

    @unittest.skipUnless(METAL_PNG.is_file(), "metal_factory.png not found")
    def test_metal_factory_red_guard_from_adb_png(self) -> None:
        im = Image.open(METAL_PNG).convert("RGB")
        self.assertTrue(vision.is_factory_screen(im))
        self.assertEqual(vision.identify_factory(im), "Nhà Máy Kim Loại")
        self.assertEqual(vision.get_queue_status(im).occupied, 5)
        self.assertEqual(vision.get_queue_status(im).empty, 1)
        self.assertEqual(vision.read_selected_stock(im), (3, 50))
        self.assertTrue(vision.has_red_missing_material(im))

    def test_rejects_non_factory_image(self) -> None:
        blank = Image.new("RGB", (1080, 2340), (30, 120, 200))
        self.assertFalse(vision.is_factory_screen(blank))

    @unittest.skipUnless(FULL_DIR.is_dir(), "Calibration frames not found")
    def test_title_loop_detection(self) -> None:
        t0 = vision.get_title_crop(Image.open(FULL_DIR / "f00.png").convert("RGB"))
        t1 = vision.get_title_crop(Image.open(FULL_DIR / "f01.png").convert("RGB"))
        self.assertTrue(vision.titles_are_same(t0, t0))
        self.assertFalse(vision.titles_are_same(t0, t1))

    @unittest.skipUnless(FULL_DIR.is_dir(), "Calibration frames not found")
    def test_selected_recipe_slot_detection(self) -> None:
        im0 = Image.open(FULL_DIR / "f08.png").convert("RGB")
        self.assertEqual(vision.get_selected_recipe_slot(im0, [0, 1]), 0)
        xuong_may = SCRATCH_ROOT / "xuong_may_popup.png"
        if xuong_may.is_file():
            im1 = Image.open(xuong_may).convert("RGB")
            self.assertEqual(vision.get_selected_recipe_slot(im1, [0, 1]), 1)

    def test_hero_speedup_banner_still_factory_screen(self) -> None:
        hero_frame = SCRATCH_ROOT / "hero_buff_frame.png"
        if hero_frame.is_file():
            im = Image.open(hero_frame).convert("RGB")
            self.assertTrue(vision.is_factory_screen(im))

    def test_collect_tray_detection(self) -> None:
        water = SCRATCH_ROOT / "inspect_water.png"
        metal = SCRATCH_ROOT / "inspect_metal.png"
        clean = SCRATCH_ROOT / "verified_after.png"
        if water.is_file():
            self.assertTrue(vision.has_collectible_items(Image.open(water).convert("RGB")))
        if metal.is_file():
            self.assertTrue(vision.has_collectible_items(Image.open(metal).convert("RGB")))
        if clean.is_file():
            self.assertFalse(vision.has_collectible_items(Image.open(clean).convert("RGB")))


if __name__ == "__main__":
    unittest.main(verbosity=2)
