# RVHS 1.6 Web Camera

Bản web app một trang, HTML/CSS/JavaScript thuần.

## Chạy ứng dụng

1. Mở `index.html` qua một máy chủ HTTPS hoặc localhost. Trình duyệt không cho phép `getUserMedia()` từ trang HTTP thông thường hoặc file:// trên nhiều thiết bị.
2. Xoay điện thoại sang landscape.
3. Cho phép quyền Camera.
4. Chọn tốc độ 30/60 FPS. App yêu cầu đúng mức đã chọn và không tự hạ xuống mức khác.
5. Chất lượng mặc định VGA 480p; có thể chuyển sang WGA 360p.

## Các phần chính

- Luồng camera thật qua `getUserMedia()`.
- Render theo `requestVideoFrameCallback()` khi trình duyệt hỗ trợ; fallback chỉ vẽ khi currentTime của video thay đổi.
- Một hàm WebGL `renderFilter()` dùng cho khung ngắm, preview Filter và thumbnail.
- Filter có state riêng theo ID; thay đổi được giữ ở draft đến khi Apply. Cancel/đóng sheet bỏ draft.
- Preview thumbnails tối đa 160×90, cập nhật tuần tự 5 lần/giây.
- VGA/WGA output, không có lựa chọn 720p/1080p.
- Flash, NightShot, zoom, ghi hình WebM, chụp PNG, OSD và Setting.

## FPS và giới hạn trình duyệt

App gửi constraint `frameRate: { exact: 30 | 60 }`, đọc lại `getSettings().frameRate`, và từ chối camera nếu không thể xác nhận tốc độ gần đúng đã chọn. Các thao tác torch/exposure/zoom cũng giữ lại constraint FPS.

Khóa FPS cảm biến không thể bảo đảm GPU/trình duyệt dựng mọi khung hình đúng 30/60 trên mọi điện thoại. App hiển thị tốc độ camera và tốc độ WebGL riêng biệt; không giả vờ rằng render output đạt mức khóa khi thiết bị không theo kịp. WebGL effects là shader mô phỏng trong trình duyệt, không phải engine NTSCRT Rust gốc.

## Yêu cầu

- Trình duyệt hỗ trợ WebGL và MediaDevices `getUserMedia()`.
- HTTPS hoặc localhost.
- Quyền camera được cấp.
