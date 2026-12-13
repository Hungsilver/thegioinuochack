# AGENTS.md — Hướng dẫn cho AI Agents (Môi trường DEV & PRODUCTION)

Dự án **TGN Auto (Thế Giới Nước Tool)** vận hành với **2 môi trường tách biệt hoàn toàn: `DEV` (phát triển & test cục bộ trên điện thoại thật)** và **`PRODUCTION` (APK ký số phát hành OTA + website `https://h-edutech.io.vn`)**.

Mọi AI Agent khi đọc hoặc chỉnh sửa repo này **bắt buộc** nắm rõ và tuân thủ sự tách biệt giữa 2 môi trường dưới đây.

---

## 1. Bảng so sánh nhanh: DEV vs PRODUCTION

| Thuộc tính | Môi trường DEV (Local Test) | Môi trường PRODUCTION (Public Release) |
| :--- | :--- | :--- |
| **Build Type** | `debug` (`android-app/app/build.gradle.kts`) | `release` (`android-app/app/build.gradle.kts`) |
| **Application ID** | `com.autoproduce.waterworld.debug` (`applicationIdSuffix = ".debug"`) | `com.autoproduce.waterworld` |
| **Tên hiển thị & Trợ năng** | `TGN Auto DEV` (`app/src/debug/res/values/strings.xml`) | `TGN Auto` (`app/src/main/res/values/strings.xml`) |
| **Version Name** | `<versionName>-dev` (`versionNameSuffix = "-dev"`) | `<versionName>` (ví dụ `6.1.0`) |
| **Chữ ký (Signing)** | Debug keystore mặc định | Release keystore cố định (`SHA-256: 2b10fca650ab0156c19504a5abf972670e9611b45a9d10f78fe81a67d263d80f`) |
| **FileProvider authority** | `${applicationId}.fileprovider` (không xung đột khi cài song song) | `${applicationId}.fileprovider` |
| **Nơi chạy / phân phối** | Cài trực tiếp lên điện thoại test (Redmi K20 Pro qua USB/Wi-Fi ADB) | Build APK + đồng bộ `web/downloads/` & `web/version.json` → deploy Cloudflare Pages `https://h-edutech.io.vn` (project `thegioinuochack`) |
| **Lệnh triển khai chính** | `powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1` | `.\build_release.ps1 -Changelog "- ..."` rồi push `main` |

> **Lưu ý quan trọng:** Nhờ `applicationIdSuffix = ".debug"` và tên `TGN Auto DEV`, app **DEV** và app **PRODUCTION** cài **song song độc lập** trên cùng 1 máy Android mà không ghi đè dữ liệu, cài đặt hay quyền của nhau.

---

## 2. Quy tắc bắt buộc cho mọi Agent (Guardrails)

1. **Không đụng app PRODUCTION đang cài trên máy test:** Khi phát triển hoặc test tính năng mới, **luôn cài và test trên bản DEV (`com.autoproduce.waterworld.debug`)**. Tuyệt đối không gỡ, ghi đè hoặc reset dữ liệu của `com.autoproduce.waterworld` trên máy người dùng khi đang dev.
2. **Không tự ý phát hành lên PRODUCTION:** Trong lúc dev/test, **không** sửa `web/downloads/`, `web/version.json`, **không** chạy `build_release.ps1` và **không `git push origin main`**. Việc push lên nhánh `main` sẽ kích hoạt GitHub Actions (`.github/workflows/deploy-cloudflare.yml`) tự động deploy thẳng lên `https://h-edutech.io.vn`. Chỉ build release và deploy khi đã pass unit test + test trực tiếp trên máy thật và được người dùng xác nhận.
3. **Bảo toàn danh sách Accessibility đang bật:** Khi dùng ADB cập nhật `settings get/put secure enabled_accessibility_services` cho bản `.debug`, phải giữ nguyên mọi service đã có (đặc biệt là `com.autoproduce.waterworld/com.autoproduce.waterworld.AutoTouchService` của bản Production).
4. **Không commit secret / khóa ký:** Các file `android-app/keystore/`, `android-app/keystore.properties`, `android-app/update.properties` là secret cục bộ, không bao giờ đưa lên Git.
5. **Quy tắc an toàn tài khoản game (Invariants):**
   - Không bao giờ chạm vào **Kim cương**, **Tăng tốc**, **Chiêu Mộ**, **Sửa Chữa**, banner VIP / `Nhận Tất Cả` khi nút đang màu xám.
   - Popup **"Mua Thể Lực"** chỉ được đóng bằng nút **✕**.
   - Nếu số Kim cương thay đổi bất thường hoặc gặp màn hình không chắc chắn → dừng bot ngay.

---

## 3. Quy trình làm việc trên môi trường DEV (Local trên Redmi K20 Pro)

### Đẩy code & cập nhật giao diện nhanh qua USB / ADB
- **Deploy 1 lần** (ưu tiên cáp USB, tự fallback sang Wi-Fi ADB nếu cần):
  ```powershell
  powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1
  ```
- **Chế độ tự động theo dõi & cập nhật liên tục (`-Watch`)** (tự build & mở lại `TGN Auto DEV` mỗi khi lưu `.kt`, `.xml`, `.kts`, ảnh trong `app/src/main`, `app/src/debug`, `app/build.gradle.kts`):
  ```powershell
  powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1 -Watch
  ```
- Tùy chọn thêm của `tools/dev_k20.ps1`: `-Serial <id>` (chỉ định thiết bị ADB), `-NoLaunch` (chỉ cài không mở lại activity), `-SkipInitial` (chỉ build khi có lần lưu file tiếp theo trong chế độ `-Watch`).

### Lưu ý kỹ thuật khi dùng ADB & Gradle trên Windows
- **Không dùng `gradle installDebug`:** Nếu trong `adb devices` có 1 thiết bị Wi-Fi đang `offline`, Gradle `installDebug` có thể bị kẹt hoặc báo lỗi. Hãy dùng `tools/dev_k20.ps1` (hoặc chạy `:app:assembleDebug` rồi `adb -s <serial> install -r -t -d`).
- **Quyền `MediaProjection` (chụp màn hình):** Do cơ chế bảo mật của Android, không thể cấp vĩnh viễn qua ADB; mỗi lần app khởi động lại cần bấm xác nhận **"Bắt đầu ngay"** 1 lần khi chạy bot.
- **Quyền Trợ năng trên MIUI:** Nếu ADB bị MIUI chặn không cho ghi `enabled_accessibility_services`, chỉ cần bật `TGN Auto DEV` 1 lần trong *Cài đặt › Trợ năng* (hoặc bật *Gỡ lỗi USB (Cài đặt bảo mật)*).
- **Cấu hình tăng tốc build (`android-app/gradle.properties`):** Đã bật `org.gradle.daemon=true`, `org.gradle.caching=true`, `org.gradle.parallel=true`, `kotlin.incremental=true`.

### Kiểm thử trên môi trường DEV
- **Unit test nhận diện trên ảnh thật (chạy mỗi lần sửa logic vision/bot):**
  ```powershell
  cd android-app
  gradle testDebugUnitTest --console=plain
  ```
  *(Nếu máy không có `gradle` trong PATH, dùng `gradle.bat` trong `C:\Users\hungs\.gradle\wrapper\dists\gradle-8.5-bin\...\gradle.bat`.)*
- **Chạy test tự động trực tiếp trên máy thật (`LiveIntelRunner`):**
  Gradle 8.5 **không** truyền `-D` system properties sang forked test JVM; phải truyền qua **biến môi trường**: `LIVE_ADB`, `LIVE_MAX_MISSIONS`, `LIVE_TIMEOUT_SEC`, `LIVE_OUT_DIR`.
- **Ghi mẫu thao tác người dùng (video + tọa độ chạm thực tế):** Dùng `tools/record_demo.py`.

---

## 4. Quy trình phát hành lên môi trường PRODUCTION

Chỉ thực hiện khi:
1. Tất cả unit test (`testDebugUnitTest`) đã pass `0` lỗi.
2. Đã chạy kiểm chứng trực tiếp trên máy thật qua bản **DEV** đạt yêu cầu.
3. Người dùng xác nhận muốn phát hành.

Các bước phát hành:
1. Kiểm tra & tăng `versionCode` và `versionName` trong `android-app/app/build.gradle.kts`.
2. Build APK Release ký số + xác minh chữ ký + tạo manifest & đồng bộ sang `web/`:
   ```powershell
   .\build_release.ps1 -Changelog "- Mô tả thay đổi..."
   ```
   Script sẽ xuất APK ra `release/TheGioiNuocTool-v<version>.apk`, verify chữ ký bằng `apksigner`, sinh `release/version.json`, đồng thời chép sang `web/downloads/` và `web/version.json`.
3. Commit và push lên `main`. Workflow `.github/workflows/deploy-cloudflare.yml` sẽ:
   - Kiểm tra thay đổi trong `android-app/`: nếu có thay đổi mà chưa có APK cùng `versionName` trong `web/downloads/`, CI tự build Release APK bằng keystore trong GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, v.v.) và verify đúng SHA-256 cert `2b10fca6...`.
   - Deploy thư mục `web/` lên Cloudflare Pages (`thegioinuochack` → `https://h-edutech.io.vn`).
   - App Production của người dùng kiểm tra OTA qua `https://h-edutech.io.vn/version.json`.

---

## 5. Cấu trúc thư mục chính

- `android-app/` — Mã nguồn Kotlin (`minSdk 26`, `targetSdk 34`):
  - `app/src/main/java/com/autoproduce/waterworld/bot/` — Logic bot (`MergeBot`, `FarmBot`, `IntelBot`)
  - `app/src/main/java/com/autoproduce/waterworld/vision/` — Nhận diện hình ảnh (`MergeVision`, `FarmVision`, `IntelVision`)
  - `app/src/main/java/com/autoproduce/waterworld/ui/` — Bong bóng nổi Messenger & giao diện (`BubbleOverlay`, `Ui`)
  - `app/src/main/java/com/autoproduce/waterworld/core/`, `data/` — `Frame`, `Ncc`, `Settings`, `Telemetry`
  - `app/src/debug/` — Tài nguyên riêng cho bản `TGN Auto DEV`
  - `app/src/test/` — Unit test trên ảnh thật & runner test ADB trực tiếp (`LiveIntelRunner`)
- `tools/` — Script hỗ trợ phát triển cục bộ (`dev_k20.ps1`, `record_demo.py`, `shot.sh`, ...)
- `web/` — Trang web giới thiệu & phân phối APK Production (`h-edutech.io.vn`, `version.json`, `downloads/`)
- `build_release.ps1`, `wrangler.toml`, `.github/workflows/deploy-cloudflare.yml` — Pipeline build & deploy Production
