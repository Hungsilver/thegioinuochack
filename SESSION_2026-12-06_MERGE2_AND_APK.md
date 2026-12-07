# Nhật Ký Phiên Làm Việc (2026-12-06 → 2026-12-07): Bot Hợp Nhất (Merge-2) & Tool Android APK v5.0

## 1. Tổng Quan & Thiết Bị Kết Nối
- **Thời gian phiên:** `2026-12-06 23:08` → `2026-12-07 07:31` (+07:00)
- **Thiết bị:** Redmi K20 Pro (`raphael`), kết nối USB ADB serial `58334192`, độ phân giải `1080×2340` (`1080×2336` qua `scrcpy-server 3.3.2`)
- **Game mục tiêu:** **Thế Giới Nước Sinh Tồn** (`com.thegioinuoc.vn/com.cocos.game.AppActivity`)
- **Trạng thái đầu phiên:** Game đang mở tại chế độ **Hợp nhất (Merge-2)** với `600` Thể lực, `30` Xu cọ, `16.72K` Kim cương.

---

## 2. Phần 1 — Bot PC Cày Chế Độ Hợp Nhất (`auto_merge.py`)

### Nâng cấp điều khiển kéo thả
- [`scrcpy_client.py`](scrcpy_client.py): Bổ sung hằng số `AMOTION_EVENT_ACTION_MOVE = 2` và phương thức `ScrcpyClient.swipe(x1, y1, x2, y2, duration_ms=160, steps=10, end_hold_ms=18)` để thực hiện kéo thả mượt trực tiếp qua control socket 32-byte.
- [`adb_client.py`](adb_client.py): Bổ sung phương thức dự phòng `ADBClient.swipe(...)`.

### Xây dựng & tối ưu `auto_merge.py`
- **Tọa độ lưới `9×7` đã hiệu chỉnh cho `1080×2340`:**
  - `GRID_X0 = 75.0`, `GRID_Y0 = 660.0`, `CELL_STEP = 132.28`, `CELL_SIZE = 132`.
  - Lọc nhãn nổi `18+` tại vùng `x < 108, 1080 <= y <= 1250` (tránh che mép ô `(3,0)` và `(4,0)`).
  - Bỏ qua nền caro xanh bằng hàm `is_checkerboard_bg()` (giữ lại được các vật phẩm màu xanh dương như Xu cọ và Thẻ tái chế).
- **Phân loại ô & Logic chơi an toàn:**
  - Phân loại mỗi ô thành `EMPTY`, `CRATE`, `COBWEB`, `GENERATOR`, `ITEM` (kèm nhận diện dấu tích xanh `has_checkmark` và khung chọn `is_selected`).
  - **Bảo vệ Kim Cương (`is_merge_screen`):** Kiểm tra 4 neo HUD (nút `(i)`, tia sét Thể Lực, biểu tượng Kim Cương, và 2 nút dưới `Kho Chứa` / `Quê Hương`) trước/sau mỗi hành động và giữa từng cú bấm sinh đồ; nếu màn hình bị tối/che bởi popup → lưu `last_merge_abort.png` và dừng khẩn cấp ngay lập tức.
  - **Bảo vệ đơn hàng:** Không chạm chai Thể Lực, ưu tiên giữ lại vật phẩm có dấu tích xanh `✓` (chỉ gộp bớt khi trên bàn có từ `>= 3` bản giống nhau để giữ ít nhất 1 bản), tự bấm nút xanh giao đơn với `deliver_sleep_sec = 0.65` để tránh bấm đúp lúc khách đổi lượt.
  - **Cơ chế bỏ qua cặp lỗi:** Chỉ ghi vào `non_mergeable` khi kéo đơn (`len(merges) == 1`) mà ô nguồn không trống, tránh bỏ sót cặp hợp lệ khi chạy batch nhiều cặp.
- **Tối ưu tốc độ (`--speed {normal,fast,turbo}`, mặc định `turbo`):**
  - Downsample `32×32` bằng box-average `4×4` trên NumPy (`cell[:128, :128].reshape(32, 4, 32, 4, 3).mean(axis=(1, 3))`).
  - Bộ lọc trước O(1) trong `compare_items()` theo tỷ lệ diện tích (`fg_count >= 0.55`) và độ lệch màu trung bình (`<= 24.0`) + nhánh thoát nhanh `(0, 0)` trước khi dò dịch chuyển `-2..2`.
  - Gộp hàng loạt các cặp `ITEM -> ITEM` không trùng ô (`find_disjoint_merges`), vuốt nhanh `95ms` / `6` bước / `end_hold_ms=15`, `max_fps=30`, chờ động bằng `wait_until` kiểm tra tất cả ô nguồn trống, và burst bấm máy tạo tối đa `8` lần/lượt (`tap_gap_sec=0.085`, kiểm tra kép mất tia sét `2` lần liên tiếp).

### Kết quả đo tốc độ & cày thực tế trong phiên
- **Thời gian xử lý ảnh (trên `final_board.png`):** Giảm từ `~756.4 ms` (`classify_board: 39.6 ms` + `find_best_merge: 716.8 ms`) xuống **`152.4 ms`** (`classify: 38.0 ms` + `merge: 114.4 ms`, nhanh hơn **~5×**).
- **Tốc độ cày thực tế qua `scrcpy`:** Tăng từ `0.70` thao tác/giây (`400` thao tác / ~`571s`) lên **`2.6` thao tác/giây** (`800` thao tác / `307.73s` ở chế độ `turbo`, nhanh hơn **~3.7×**).
- **Tổng kết tài nguyên từ đầu đến cuối phiên:**
  - **Thể lực:** `600` → **`0`** (cày cạn sạch toàn bộ, dừng an toàn đúng lúc popup *Mua Thể Lực* hiện ra).
  - **Xu cọ:** `30` → **`366`** (**+336 xu cọ**).
  - **Kim cương:** **`16.72K`** → **`16.72K`** (**0 kim cương bị tiêu**).

---

## 3. Phần 2 — Tool Android `.apk` (`TheGioiNuocTool-v5.0.apk`)

Mở rộng dự án Kotlin tại [`android-app/`](android-app/) (`com.autoproduce.waterworld`, `versionCode = 9`, `versionName = "5.0.0"`) để chạy auto trực tiếp trên điện thoại mà không cần PC:

### Các thành phần đã thêm / nâng cấp
- [`MergeModule.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/MergeModule.kt): Port toàn bộ engine Merge-2 sang Kotlin thuần (`isMergeScreen`, `classifyBoard`, `compareItems`, `findDisjointMerges`, `detectReadyOrderButtons`, vòng lặp burst bấm máy có kiểm tra an toàn từng tap và tái sử dụng/recycle `Bitmap`).
- [`AutoTouchService.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/AutoTouchService.kt): Bổ sung `tapMergeSafe()` (chặn chạm `refY < 130`, giỏ hàng `refX > 880 && refY < 240`, thanh dưới `refY > 1920`) và `dragMergeSafe()` (chỉ cho phép kéo trong vùng lưới `9×7`).
- [`BotConfig.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/BotConfig.kt): Bổ sung `MergeSpeed` (`NORMAL`, `FAST`, `TURBO`), `enableMergeModule`, `mergeMaxActionsPerCycle`, cùng các trường telemetry `totalMerges`, `totalMergeOrders`, `mergeSummary`.
- [`ProductionEngine.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/ProductionEngine.kt): Tự động nhận diện khi người dùng đang mở màn hình Hợp Nhất để điều phối chạy `MergeModule`.
- [`FloatingOverlay.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/FloatingOverlay.kt): Cửa sổ bong bóng nổi kiểu Messenger neo ở góc trên trái `(dp(4), dp(56))` (tránh che lưới chơi & HUD); bấm vào mở rộng bảng điều khiển với lưới 2×2 công tắc (`🧩 Hợp nhất`, `🏭 Sản xuất`, `🤿 Trục vớt`, `🧹 Nhặt rác`), nút `▶ Chạy` / `1×` / `⏹ Dừng`, đổi nhanh tốc độ `MergeSpeed`, KPI và mini log.
- [`MainActivity.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/MainActivity.kt): Bổ sung dòng theo dõi `🧩 Hợp Nhất` ở tab **Giám Sát** và công tắc bật/tắt, nút chọn tốc độ, stepper giới hạn thao tác ở tab **Tùy Chỉnh**.
- [`ScreenCaptureService.kt`](android-app/app/src/main/java/com/autoproduce/waterworld/ScreenCaptureService.kt) & [`app/build.gradle.kts`](android-app/app/build.gradle.kts): Cập nhật hiển thị `🧩+N` ở thông báo đếm ngược và nâng phiên bản lên `5.0.0`.

### Build & Trạng thái cài đặt APK
- **Build thành công:** `gradle.bat assembleDebug --no-daemon` (`BUILD SUCCESSFUL in 1m 29s`).
- **File APK xuất ra:** [`TheGioiNuocTool-v5.0.apk`](TheGioiNuocTool-v5.0.apk) (`3,448,997` bytes) và đã chép sẵn lên điện thoại tại `/sdcard/Download/TheGioiNuocTool-v5.0.apk`.
- **Trạng thái cài đặt trên Redmi K20 Pro:** `adb install` ban đầu gặp `INSTALL_FAILED_USER_RESTRICTED` (MIUI yêu cầu xác nhận trên máy hoặc bật *Cài đặt qua USB*). Đến cuối phiên (`07:31`), máy đang mở trình cài đặt MIUI (`NewInstallerPrepareActivity`) để người dùng xác nhận hoàn tất cài đặt.

---

## 4. Lệnh Chạy Nhanh

### Chạy bot PC (`auto_merge.py`)
```powershell
cd d:\game

# Quét nhanh bảng 9x7 (an toàn, không chạm màn hình)
python auto_merge.py --scan --device 58334192

# Chạy cày chế độ Hợp nhất tốc độ turbo (mặc định)
python auto_merge.py --device 58334192 --max-actions 800

# Tùy chọn tốc độ chậm hơn nếu muốn
python auto_merge.py --device 58334192 --speed fast --max-actions 500
```

### Build lại & cài APK từ mã nguồn
```powershell
cd d:\game\android-app
& "C:\Users\hungs\.gradle\wrapper\dists\gradle-8.5-bin\5t9huq95ubn472n8rpzujfbqh\gradle-8.5\bin\gradle.bat" assembleDebug --no-daemon
Copy-Item "d:\game\android-app\app\build\outputs\apk\debug\app-debug.apk" "d:\game\TheGioiNuocTool-v5.0.apk" -Force
adb -s 58334192 install -r d:\game\TheGioiNuocTool-v5.0.apk
```
