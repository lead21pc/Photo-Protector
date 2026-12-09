# Protected Photos

Ứng dụng Android cá nhân, **100% offline**, giúp tạo bản sao riêng cho ảnh quan trọng trong bộ nhớ ứng dụng và khôi phục lại thư viện ảnh khi ảnh gốc không còn truy cập được.

---

## Cấu trúc repository

- **Thư mục gốc (`:app`)**: phiên bản remake mới nhất (`io.github.lead21pc.photoprotector`, Kotlin + Jetpack Compose, tiếng Việt).
- **`legacy/`**: lưu trữ lịch sử để đối chiếu, không tham gia vào build hiện tại:
  - [`legacy/photo-guardian/`](legacy/photo-guardian/): bản mẫu AI Studio gốc (`com.photoguardian.app`).
  - [`legacy/planning-docs/`](legacy/planning-docs/): tài liệu kế hoạch và milestone ban đầu.

---

## Tính năng và cơ chế hoạt động

1. **Chọn ảnh qua bộ chọn hệ thống (`OpenDocument`)**
   - Không yêu cầu quyền đọc toàn bộ thư viện ảnh (`READ_MEDIA_IMAGES`) và không có quyền `INTERNET`.
   - Chọn ảnh chỉ đọc tên hiển thị; chưa sao chép dữ liệu cho tới khi người dùng bấm **Bảo vệ**.
2. **Bảo vệ an toàn (`ProtectPhotoWorker`)**
   - Đọc luồng nguồn đúng 1 lượt vào tệp tạm `.part`, vừa sao chép vừa tính SHA-256 và nhận diện định dạng ảnh qua magic bytes.
   - Gọi `fsync` lên tệp tạm, đọc lại kiểm tra khớp SHA-256, rồi đổi tên nguyên tử sang `copy-<uuid>.vault` kèm tệp siêu dữ liệu `copy-<uuid>.meta.json`.
   - Quá trình đọc từ nguồn bên ngoài chạy **ngoài khoá đồng thời** để nguồn chậm không treo thao tác xem kho.
   - Ảnh gốc luôn được giữ nguyên, không bao giờ bị sửa hay xoá.
3. **Chống mất kho khi hỏng hoặc mất cơ sở dữ liệu**
   - `SafeOpenHelperFactory` chặn hành vi xoá im lặng mặc định của Room khi SQLite phát hiện hỏng DB: sao lưu tệp lỗi sang `.corrupt-*`, rồi tự dựng lại chỉ mục từ các tệp `.vault` và `.meta.json`.
   - Cơ chế dọn dẹp (`cleanupTempFilesOnly`) **chỉ xoá tệp tạm `.part` / `.meta.part`**, tuyệt đối không xoá `.vault` hay `.meta.json`.
4. **Kiểm tra tách biệt bản sao kho và ảnh gốc**
   - Khi mở ứng dụng hoặc xoay màn hình chỉ kiểm tra nhanh thuộc tính tệp (`O(1)`), không tự động băm lại toàn bộ kho.
   - Nút **Kiểm tra toàn vẹn** thực hiện xác minh SHA-256 toàn bộ kho kèm thanh tiến độ từng ảnh.
   - Kiểm tra ảnh gốc (`OriginalChecker`) có giới hạn thời gian 5 giây; khi ảnh gốc bị xoá hoặc bị thu hồi quyền đọc, ứng dụng báo trung thực **"Không truy cập được ảnh gốc"** kèm nút **Khôi phục**.
5. **Khôi phục đã xác minh (`RestorePhotoWorker`)**
   - Xác minh SHA-256 của bản sao `.vault` trước khi xuất.
   - Tạo mục mới trong `Pictures/ProtectedPhotos` qua `MediaStore` ở trạng thái ẩn (`IS_PENDING = 1`), ghi dữ liệu, **đọc lại xác minh khớp SHA-256 khi vẫn đang `IS_PENDING = 1`**, rồi mới công bố ra thư viện (`IS_PENDING = 0`).
   - Giữ nguyên bản sao `.vault` trong kho và giữ nguyên đường dẫn `originalUri` cũ.

---

## Giới hạn lưu trữ

- Không đồng bộ đám mây, không tài khoản, không theo dõi, không gửi dữ liệu ra ngoài thiết bị.
- Các bản sao được lưu trong sandbox riêng của ứng dụng (`files/protected_vault/`) không mã hoá thêm.
- **Gỡ cài đặt hoặc xoá dữ liệu ứng dụng sẽ làm mất toàn bộ bản sao và cơ sở dữ liệu.** Đây không phải giải pháp sao lưu chống mất máy hay hỏng phần cứng.

---

## Yêu cầu môi trường & Lệnh build / test

- **JDK**: Java 21 (`JAVA_HOME`)
- **Android SDK**: `compileSdk = 37` (`android-37.0`), `targetSdk = 36`, `minSdk = 29` (Android 10+)
- **Toolchain**: Gradle `9.6.1`, AGP `9.5.3` (built-in Kotlin `2.2.10`), KSP `2.3.15`, Room `2.8.5`, WorkManager `2.12.0`, Compose BOM `2026.09.00`, Robolectric `4.18.1`

Chạy từ thư mục gốc repository:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'
.\gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-daemon
```
