# Tự Động Sản Xuất — Thế Giới Nước Sinh Tồn

Công cụ Python điều khiển điện thoại **Redmi K20 Pro** (`1080×2340`) qua **`scrcpy-server 3.3.2`** (H.264 stream + control socket 32 byte, tốc độ cao, chạy ngầm không bật cửa sổ) để tự động xếp hàng sản xuất cho toàn bộ các nhà máy trong game **Thế Giới Nước Sinh Tồn**.

## Yêu Cầu
- Python 3.10+ (`Pillow`, `av`)
- `adb` và `scrcpy` (v3.3.2) trong `PATH`
- Điện thoại đã kết nối ADB Wi-Fi (`192.168.0.102:5555`) hoặc USB (`58334192`)
- **Mở sẵn bất kỳ 1 nhà máy sản xuất nào trong game** trước khi chạy

## Cách Chạy Nhanh

```powershell
cd d:\game

# 1. Chỉ quét và in trạng thái toàn bộ nhà máy (an toàn, không bấm sản xuất)
python auto_produce.py --scan

# 2. Mô phỏng logic chọn món & kiểm tra thiếu nguyên liệu (không bấm sản xuất)
python auto_produce.py --dry-run

# 3. Chạy thật 1 vòng đầy đủ qua toàn bộ nhà máy
python auto_produce.py --once

# 4. Chạy lặp tự động mỗi 120 giây (Ctrl+C để dừng sạch)
python auto_produce.py --loop --interval 120
```

### Tùy Chọn Bổ Sung
- `--target-stock 50`: Thay đổi ngưỡng tồn kho mục tiêu (mặc định `45/50`).
- `--backend adb`: Chuyển sang chế độ ADB dự phòng nếu không dùng `scrcpy`.
- Chỉnh sửa [`config.json`](config.json) để đổi IP điện thoại, tắt nhà máy cụ thể (`disabled_indices`) hoặc ép thứ tự ưu tiên ô công thức (`preferred_slots`).

## Cơ Chế An Toàn
- **Chống tiêu nhầm Kim Cương:** Luôn quét pixel đỏ tại vùng `Yêu Cầu Sản Xuất` trước mỗi lần bấm `Sản Xuất`. Nếu thiếu nguyên liệu → bỏ qua ngay.
- **Chống bấm mù khi có popup:** Nếu giao diện không còn là màn hình xưởng → dừng khẩn cấp ngay lập tức.
- **Xác nhận hàng chờ:** Sau mỗi cú bấm `Sản Xuất`, tự kiểm tra số ô hàng chờ tăng lên mới tiếp tục.

## Chế Độ Hợp Nhất (Merge-2) & App Android (`.apk`)
- **Bot PC tốc độ cao:** [`auto_merge.py`](auto_merge.py) hỗ trợ tự động cày màn hình **Hợp nhất** (`--scan`, `--dry-run`, `--speed {normal,fast,turbo}`, `--max-actions`).
- **Tool Android cài trực tiếp trên máy:** [`TheGioiNuocTool-v5.0.apk`](TheGioiNuocTool-v5.0.apk) (mã nguồn tại [`android-app/`](android-app/)), tích hợp giao diện chính + bong bóng nổi kiểu Messenger để bật/tắt nhanh **Hợp nhất**, **Sản xuất**, **Trục vớt**, **Nhặt rác**.
- **Nhật ký chi tiết phiên phát triển 2026-12-06:** [`SESSION_2026-12-06_MERGE2_AND_APK.md`](SESSION_2026-12-06_MERGE2_AND_APK.md).
