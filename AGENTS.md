# AGENTS.md — Hướng dẫn cho AI Agents

Dự án **TGN Auto (Thế Giới Nước Tool)** chỉ có **một app duy nhất: `com.autoproduce.waterworld` (TGN Auto)**. Từ 23/12/2026 không còn app DEV riêng (`com.autoproduce.waterworld.debug`): code được sửa và test ngay trên bản chính cài ở máy test, sau đó phát hành OTA qua `https://h-edutech.io.vn`.

---

## 1. Bản phát triển và bản phát hành

| | Bản phát triển (`debug`) | Bản phát hành (`release`) |
| :--- | :--- | :--- |
| **Application ID, tên app** | `com.autoproduce.waterworld`, TGN Auto | như bên trái |
| **Chữ ký** | Release keystore (`SHA-256: 2b10fca650ab0156c19504a5abf972670e9611b45a9d10f78fe81a67d263d80f`) | như bên trái |
| **Version Name** | `<versionName>-dev` | `<versionName>` |
| **Debuggable** (`run-as` đọc/ghi được dữ liệu app) | Có | Không |
| **Nơi chạy** | Chỉ máy test, qua ADB | Người dùng, qua website/OTA |
| **Lệnh** | `powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1` | `.\build_release.ps1 -Changelog "- ..."` rồi push `main` |

Hai bản cùng ID và cùng khóa nên cài đè qua lại được, **giữ nguyên cài đặt và quyền**. Trả máy test về bản phát hành: `adb install -r release/TheGioiNuocTool-v<version>.apk`.

---

## 2. Quy tắc bắt buộc cho mọi Agent (Guardrails)

1. **Luôn cài đè (`install -r`), không gỡ app trên máy test:** gỡ là mất cài đặt và quyền của người dùng. Nếu báo lệch chữ ký thì dừng và hỏi. Cài đè sẽ tắt bot đang chạy, nên kiểm tra logcat `TGNAuto` trước khi cài.
2. **Không tự ý phát hành:** Trong lúc phát triển, **không** sửa `web/downloads/`, `web/version.json`, **không** chạy `build_release.ps1` và **không `git push origin main`** (push `main` sẽ tự deploy lên `https://h-edutech.io.vn`). Không bao giờ đưa APK `debug` lên web. Chỉ phát hành khi đã pass unit test, test trên máy thật và được người dùng xác nhận.
3. **Bảo toàn danh sách Accessibility đang bật:** Khi dùng ADB ghi `enabled_accessibility_services`, phải giữ nguyên mọi service đã có.
4. **Không commit secret / khóa ký:** Các file `android-app/keystore/`, `android-app/keystore.properties`, `android-app/update.properties` là secret cục bộ, không bao giờ đưa lên Git.
5. **Quy tắc an toàn tài khoản game (Invariants):**
   - Không bao giờ chạm vào **Kim cương**, **Tăng tốc**, **Chiêu Mộ**, **Sửa Chữa**, banner VIP / `Nhận Tất Cả` khi nút đang màu xám.
   - Popup **"Mua Thể Lực"** chỉ được đóng bằng nút **✕**.
   - Nếu số Kim cương thay đổi bất thường hoặc gặp màn hình không chắc chắn → dừng bot ngay.

---

## 3. Quy trình phát triển (trên Redmi K20 Pro)

### Đẩy code & cập nhật giao diện nhanh qua USB / ADB
- **Deploy 1 lần** (ưu tiên cáp USB, tự fallback sang Wi-Fi ADB nếu cần):
  ```powershell
  powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1
  ```
- **Chế độ tự động theo dõi & cập nhật liên tục (`-Watch`)** (tự build & mở lại app mỗi khi lưu `.kt`, `.xml`, `.kts`, ảnh trong `app/src/main`, `app/build.gradle.kts`):
  ```powershell
  powershell -ExecutionPolicy Bypass -File tools/dev_k20.ps1 -Watch
  ```
- Tùy chọn thêm của `tools/dev_k20.ps1`: `-Serial <id>` (chỉ định thiết bị ADB), `-NoLaunch` (chỉ cài không mở lại activity), `-SkipInitial` (chỉ build khi có lần lưu file tiếp theo trong chế độ `-Watch`).

### Lưu ý kỹ thuật khi dùng ADB & Gradle trên Windows
- **Không dùng `gradle installDebug`:** Nếu trong `adb devices` có 1 thiết bị Wi-Fi đang `offline`, Gradle `installDebug` có thể bị kẹt hoặc báo lỗi. Hãy dùng `tools/dev_k20.ps1` (hoặc chạy `:app:assembleDebug` rồi `adb -s <serial> install -r -t -d`).
- **Quyền `MediaProjection` (chụp màn hình):** Do cơ chế bảo mật của Android, không thể cấp vĩnh viễn qua ADB; mỗi lần app khởi động lại cần bấm xác nhận **"Bắt đầu ngay"** 1 lần khi chạy bot.
- **Quyền Trợ năng trên MIUI:** Nếu ADB bị MIUI chặn không cho ghi `enabled_accessibility_services`, chỉ cần bật `TGN Auto` 1 lần trong *Cài đặt › Trợ năng* (hoặc bật *Gỡ lỗi USB (Cài đặt bảo mật)*).
- **Cấu hình tăng tốc build (`android-app/gradle.properties`):** Đã bật `org.gradle.daemon=true`, `org.gradle.caching=true`, `org.gradle.parallel=true`, `kotlin.incremental=true`.

### Kiểm thử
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

## 4. Quy trình phát hành PRODUCTION

Chỉ thực hiện khi:
1. Tất cả unit test (`testDebugUnitTest`) đã pass `0` lỗi.
2. Đã chạy kiểm chứng trực tiếp trên máy thật qua bản phát triển đạt yêu cầu.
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
  - `app/src/test/` — Unit test trên ảnh thật & runner test ADB trực tiếp (`LiveIntelRunner`)
- `tools/` — Script hỗ trợ phát triển cục bộ (`dev_k20.ps1`, `record_demo.py`, `shot.sh`, ...)
- `web/` — Trang web giới thiệu & phân phối APK Production (`h-edutech.io.vn`, `version.json`, `downloads/`)
- `build_release.ps1`, `wrangler.toml`, `.github/workflows/deploy-cloudflare.yml` — Pipeline build & deploy Production
