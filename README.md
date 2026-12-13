# TGN Auto — Thế Giới Nước Sinh Tồn (Android)

App Android cài trực tiếp trên điện thoại, điều khiển bằng bong bóng nổi kiểu Messenger. Hỗ trợ **3 chế độ chính**:

- **Auto Hợp nhất** (Trung Tâm Chỉ Huy → Quê Hương → Hợp nhất): tự dò bàn cờ, gộp đồ, mở mạng nhện, bấm máy sinh đồ, giao đơn, chờ hồi thể lực.
- **Auto Nông trại** (thử nghiệm): thu hoạch bằng liềm, tự gieo theo thứ tự ưu tiên hoặc theo cấu hình từng ô.
- **Auto Tình báo liên minh**: ưu tiên nhận thưởng ✅, điều phối liên tục 3 hạm đội làm nhiệm vụ theo độ hiếm.

> **Dành cho AI Agent / Dev:** Đọc kỹ [AGENTS.md](AGENTS.md) để nắm rõ quy tắc tách biệt 2 môi trường **DEV** (`TGN Auto DEV`) và **PRODUCTION** (`TGN Auto`).

## Bảo vệ tài khoản
- Chỉ chạm trong bàn cờ và khay đơn; xác nhận lại màn hình trước mỗi lần chạm.
- Bảng "Mua Thể Lực" chỉ được đóng bằng nút ✕.
- Số Kim Cương thay đổi → bot dừng ngay.

## Mã nguồn
- `android-app/` — app Kotlin (minSdk 26, target 34). Thư mục chính: `bot/` (`MergeBot`, `FarmBot`, `IntelBot`), `vision/` (nhận diện), `ui/` (bong bóng, bảng điều khiển), `core/`, `data/`, `src/debug/`.
- Test nhận diện trên ảnh thật: `cd android-app; gradle testDebugUnitTest`.
- `design/make_logo.py` — tạo logo, icon, banner từ ảnh game.
- `tools/` — script hỗ trợ phát triển (`dev_k20.ps1` cài bản DEV qua USB/ADB, `record_demo.py`, `shot.sh`, ...).
- `web/` — trang tải h-edutech.io.vn (Cloudflare Pages).

## Môi trường phát triển (DEV)
Cài song song app **`TGN Auto DEV`** (`com.autoproduce.waterworld.debug`) lên điện thoại test mà không đụng bản Production:
```powershell
powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1        # Build + cài + mở app 1 lần
powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1 -Watch # Tự build & cập nhật mỗi khi lưu file
```

## Phát hành (PRODUCTION)
```powershell
.\build_release.ps1 -Changelog "- ..."
```
Build APK release đã ký (khóa trong `android-app/keystore/`, không commit), chép vào `web/downloads/` và cập nhật `web/version.json`. Push lên `main` sẽ tự deploy trang web qua GitHub Actions.
