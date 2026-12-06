# Thiết Kế Chi Tiết & Kịch Bản Demo – AJP201 Đề 24 (Mô Phỏng Thang Máy)

Tài liệu này tóm tắt nguyên lý hoạt động cốt lõi của hệ thống để hỗ trợ rà soát kiến trúc, chạy kiểm thử và trình bày khi bảo vệ đồ án.

---

## 1. Thuật toán LOOK kết hợp `TreeSet<Integer>`

- **Cấu trúc lưu trữ:** `ElevatorController` duy trì 2 tập tầng dừng đã sắp xếp tăng dần và không trùng lặp: `upStops` (chiều lên) và `downStops` (chiều xuống).
- **Truy vấn $O(\log n)$:**
  - `hasStopAboveLocked(floor)` gọi `upStops.higher(floor)` / `downStops.higher(floor)`.
  - `hasStopBelowLocked(floor)` gọi `upStops.lower(floor)` / `downStops.lower(floor)`.
  - `findNearestStopLocked(floor)` khi thang vừa thức dậy từ `IDLE` dùng `ceiling(floor)` và `floor(floor)` để chọn điểm gần nhất.
- **Đảo chiều thông minh (LOOK vs SCAN):** Khác với SCAN (chạy hết lên tầng 10 hoặc xuống tầng 1), LOOK đảo chiều ngay khi không còn yêu cầu nào phía trước theo hướng hiện tại, giúp giảm đáng kể thời gian di chuyển rỗng.

---

## 2. Cơ chế đồng bộ hóa & Phòng chống Deadlock

1. **Producer – Consumer (`synchronized` + `wait()` + `notifyAll()`):**
   - Nhiều luồng `ClientHandler` gọi `submitRequest()` (được `synchronized`), thêm khách vào `waitingPassengers` + `TreeSet` rồi gọi `notifyAll()`.
   - Luồng `ElevatorWorker` khi rảnh gọi `waitForWork()` sử dụng vòng lặp `while (running && !hasPendingWork()) wait();` để ngủ ở mức CPU 0% và chống *spurious wakeup*.
2. **Phát sự kiện ngoài khối `synchronized`:**
   - Trong `ElevatorController`, mọi lời gọi `EventListener` (`onStateChanged`, `onPassengerPickedUp`, `onPassengerDroppedOff`) đều thực hiện **sau khi đã thoát khối `synchronized`**, tránh giữ khóa controller khi đang ghi CSV hoặc gửi dữ liệu qua Socket.
3. **Định tuyến thông báo không bị Race Condition:**
   - Trong `ElevatorServer.submitRequestForClient()`, lời gọi `chosen.submitRequest(...)` và `requestOwners.put(request.requestId(), handler)` nằm chung trong `synchronized (chosen)`, bảo đảm `ElevatorWorker` không bao giờ đón khách trước khi ánh xạ chủ sở hữu được đăng ký.
4. **Chống Deadlock cho 2 thang máy bằng `Snapshot`:**
   - `DispatchPolicy` chỉ đọc bản ghi bất biến `ElevatorController.Snapshot` từ từng thang độc lập thay vì giữ đồng thời 2 khóa controller.

---

## 3. Công thức chấm điểm `DispatchPolicy` (Mở rộng 2 thang máy)

| Chiến lược | Nguyên tắc chọn thang |
| :--- | :--- |
| `NearestSmartPolicy` (mặc định) | `score = 10 * |currentFloor - fromFloor| + 15 * pendingLoad + bonus/penalty` (`-5` nếu IDLE & rảnh tải; `-8` nếu cùng chiều tiện đường đón; `+25` nếu cùng chiều đã đi qua; `+20` nếu ngược chiều). Điểm thấp nhất được chọn. |
| `LeastLoadedPolicy` (dự phòng) | Ưu tiên thang có `pendingLoad` nhỏ nhất; nếu bằng nhau chọn thang ở gần `fromFloor` nhất. |

---

## 4. Kịch bản Demo nhanh (4 Terminal) & Phân tích CSV

```powershell
# 1. Biên dịch & chạy toàn bộ kiểm thử (bao gồm ca biên và benchmark 2 chính sách)
javac -encoding UTF-8 -d out (Get-ChildItem -Path src -Recurse -Filter *.java | ForEach-Object { $_.FullName }) test\DispatchAndLookEdgeTest.java test\StressBenchmarkTest.java
java -cp out DispatchAndLookEdgeTest
java -cp out StressBenchmarkTest

# 2. Chạy Demo thực tế bằng JAR
# Terminal 1 (Server):
java -jar elevator-server.jar
# Terminal 2, 3, 4 (3 Client song song):
java -jar elevator-client.jar
# Gửi thử: CALL 2 7 | CALL 8 1 | CALL 3 9 | STATUS | STATS | QUIT

# 3. Phân tích chuyên sâu dữ liệu CSV sau khi tắt Server (Ctrl+C)
java -cp out analytics.CsvReportAnalyzer
```
