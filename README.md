# LiveSub — Live Caption & Translate (Android)

Ứng dụng Android (Kotlin, hỗ trợ **Android 10+ / API 29+**) hiển thị **phụ đề trực tiếp & dịch trực tiếp song ngữ** nổi đè lên tất cả ứng dụng video và trình duyệt web (YouTube, Chrome, TikTok, Facebook, video offline...).

## Tính năng chính (Hybrid — Hướng 3)
- **Thu âm thanh nội bộ (`MediaProjection` + `AudioPlaybackCapture`)**: Nghe thẳng tiếng video/web (đeo tai nghe vẫn hoạt động).
- **Chế độ dự phòng Micro**: Dùng cho các ứng dụng bật DRM chặn ghi âm nội bộ (Netflix, một số web bản quyền).
- **2 chế độ nhận diện giọng nói (ASR):**
  - **Offline (Vosk)**: 0đ vĩnh viễn, không cần mạng sau khi tải model ngôn ngữ (32MB – 83MB tùy ngôn ngữ).
  - **Cloud Free (Groq Whisper `whisper-large-v3-turbo`)**: Nhận diện siêu chuẩn (~95%), hỗ trợ **tự động phát hiện ngôn ngữ**, dùng API Key miễn phí tại [console.groq.com](https://console.groq.com/) (không cần thẻ thanh toán).
- **Dịch Offline (Google ML Kit Translation)**: Miễn phí 100%, không cần API Key, tự tải gói dịch khi dùng lần đầu.
- **Khung phụ đề nổi kéo thả (`SYSTEM_ALERT_WINDOW`)**: Tùy chỉnh cỡ chữ, độ mờ nền, bật/tắt dòng gốc, lưu vị trí kéo thả tự động.

## Cách lấy file `.apk` tự động qua GitHub Actions (không cần cài Android Studio)
1. Tạo 1 repository mới trên GitHub (ví dụ `LiveSub-Android`) và đẩy mã nguồn lên nhánh `main`.
2. Vào tab **Actions** trên GitHub → chọn workflow **Build Android APK** → chờ ~3–5 phút chạy xong.
3. Kéo xuống mục **Artifacts** → tải **`LiveSub-Android-APK`**, giải nén lấy file `app-debug.apk` và cài lên điện thoại Android.

## Cách sử dụng trên điện thoại
1. Mở app **LiveSub**.
2. Chọn **Ngôn ngữ video (nguồn)** → **Ngôn ngữ phụ đề (đích)**.
3. Chọn **Offline (Vosk)** (rồi bấm *Tải model Offline* 1 lần) **hoặc** **Cloud (Groq Whisper)** (dán API Key miễn phí từ `console.groq.com`).
4. Bấm **Bắt đầu Live Caption & Dịch** → cấp quyền *Hiển thị trên ứng dụng khác* + *Ghi âm / Chia sẻ màn hình âm thanh*.
5. Mở YouTube / Chrome / TikTok và xem phụ đề dịch trực tiếp ngay trên video!
