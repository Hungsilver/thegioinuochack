# TGN Auto — Thế Giới Nước Sinh Tồn (Android)

App Android cài trực tiếp trên điện thoại, điều khiển bằng bong bóng nổi kiểu Messenger. Có 2 chức năng:

- **Auto Hợp nhất** (Trung Tâm Chỉ Huy → Quê Hương → Hợp nhất): tự dò bàn cờ, gộp đồ, mở mạng nhện, bấm máy sinh đồ, giao đơn, chờ hồi thể lực.
- **Auto Nông trại** (thử nghiệm): thu hoạch bằng liềm, tự gieo theo thứ tự ưu tiên hoặc theo cấu hình từng ô.

## Bảo vệ tài khoản
- Chỉ chạm trong bàn cờ và khay đơn; xác nhận lại màn hình trước mỗi lần chạm.
- Bảng "Mua Thể Lực" chỉ được đóng bằng nút ✕.
- Số Kim Cương thay đổi → bot dừng ngay.

## Mã nguồn
- `android-app/` — app Kotlin (minSdk 26, target 34). Thư mục chính: `bot/` (FarmBot, MergeBot), `vision/` (nhận diện), `ui/` (bong bóng, bảng điều khiển), `core/`, `data/`.
- Test nhận diện trên ảnh thật: `cd android-app; gradle testDebugUnitTest`.
- `design/make_logo.py` — tạo logo, icon, banner từ ảnh game.
- `tools/` — script hỗ trợ khi phát triển (chụp màn hình qua adb, dò nông trại).
- `web/` — trang tải h-edutech.io.vn (Cloudflare Pages).

## Phát hành
```powershell
.\build_release.ps1 -Changelog "- ..."
```
Build APK release đã ký (khóa trong `android-app/keystore/`, không commit), chép vào `web/downloads/` và cập nhật `web/version.json`. Push lên `main` sẽ tự deploy trang web qua GitHub Actions.
