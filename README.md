# AJP201 – Đ24: Hệ Thống Mô Phỏng Thang Máy (TCP Đa Luồng)

Ứng dụng mô phỏng hệ thống điều khiển thang máy theo mô hình **TCP Client–Server đa luồng**, viết bằng **Java JDK 17+ thuần** (chỉ sử dụng thư viện chuẩn: `java.net`, `java.io`, `java.nio`, `java.util`, `java.util.concurrent`, `java.time`). Không sử dụng thư viện ngoài, Spring hoặc Swing.

---

## 1. Cấu trúc dự án

```text
AJP201_D24_Elevator/
├── src/
│   ├── config/
│   │   └── Config.java               # Cấu hình tập trung (cổng, số tầng, tốc độ, số luồng, số thang, đường dẫn CSV)
│   ├── model/
│   │   ├── Direction.java            # Enum hướng di chuyển (UP, DOWN, NONE)
│   │   ├── ElevatorState.java        # Enum trạng thái thang (IDLE, MOVING_UP, MOVING_DOWN, DOOR_OPEN)
│   │   ├── PassengerRequest.java     # Record yêu cầu gọi thang bất biến
│   │   ├── TripStat.java             # Record thống kê từng chuyến đi (waitTimeMs, travelTimeMs)
│   │   └── StateLog.java             # Record nhật ký trạng thái thang theo thời gian
│   ├── exception/
│   │   ├── InvalidFloorException.java# Ngoại lệ tầng không hợp lệ
│   │   └── ProtocolException.java    # Ngoại lệ lệnh TCP sai định dạng
│   ├── core/
│   │   ├── ElevatorController.java   # Lõi thuật toán LOOK, TreeSet, synchronized/wait/notifyAll
│   │   ├── ElevatorWorker.java       # Luồng mô phỏng di chuyển từng tầng, mở cửa đón/trả khách
│   │   └── DispatchPolicy.java       # (Mở rộng) Interface chiến lược phân việc cho 2 thang máy
│   ├── network/
│   │   ├── ElevatorServer.java       # TCP ServerSocket + ExecutorService + ánh xạ requestId -> Client
│   │   ├── ClientHandler.java        # Xử lý kết nối từng Client, phân tích lệnh và gửi thông báo riêng
│   │   └── PassengerClient.java      # TCP Client đa luồng (nhập phím + nhận thông báo real-time song song)
│   └── analytics/
│       └── StatsService.java         # Thống kê bằng Java Streams/Collectors và xuất CSV qua java.nio.file
├── test/                             # Các bộ kiểm thử tích hợp theo từng giai đoạn (Step1Test -> Step6Test)
├── data/                             # Thư mục tự sinh chứa state_log.csv và trip_stats.csv
├── elevator-server.jar               # File JAR chạy Server
├── elevator-client.jar               # File JAR chạy Client
├── git-log.txt                       # Lịch sử phiên bản xuất từ git log --stat
└── README.md
```

---

## 2. Kỹ thuật bắt buộc và vị trí áp dụng

| Kỹ thuật | Vị trí cài đặt | Mục đích sử dụng |
| :--- | :--- | :--- |
| `synchronized`, `wait()`, `notifyAll()` | `core/ElevatorController.java` | Bảo vệ trạng thái dùng chung khi nhiều Client gọi đồng thời; cho luồng thang ngủ khi `IDLE` và đánh thức ngay khi có yêu cầu mới |
| `TreeSet<Integer>` | `core/ElevatorController.java` (`upStops`, `downStops`) | Lưu tập tầng chờ đã sắp xếp, khử trùng lặp, hỗ trợ truy vấn `higher`/`lower`/`ceiling`/`floor` độ phức tạp $O(\log n)$ cho thuật toán LOOK |
| `enum` trạng thái & hướng | `model/ElevatorState.java`, `model/Direction.java` | Định nghĩa tập trạng thái và hướng an toàn kiểu lúc biên dịch |
| `record` | `model/PassengerRequest.java`, `TripStat.java`, `StateLog.java` | Lưu dữ liệu truyền giữa các luồng dưới dạng bất biến (immutable) |
| Ngoại lệ tự định nghĩa | `exception/InvalidFloorException.java`, `ProtocolException.java` | Phân tách rõ lỗi nghiệp vụ tầng và lỗi cú pháp giao thức TCP |
| Socket TCP đa luồng + `ExecutorService` | `network/ElevatorServer.java`, `ClientHandler.java`, `PassengerClient.java` | Phục vụ đồng thời nhiều hành khách, quản lý vòng đời luồng và đóng kết nối an toàn |
| `try-with-resources` | `ElevatorServer`, `ClientHandler`, `PassengerClient`, `StatsService` | Đảm bảo tự động đóng `ServerSocket`, `Socket`, luồng đọc/ghi mạng và tệp CSV |
| Java Streams & Collectors | `analytics/StatsService.java` | Tính `avg`/`min`/`max` thời gian chờ & di chuyển (`summarizingLong`), nhóm theo tầng gọi (`groupingBy` + `TreeMap`) |
| `java.nio.file` & CSV | `analytics/StatsService.java` | Ghi và đọc lịch sử trạng thái (`data/state_log.csv`) và thống kê chuyến đi (`data/trip_stats.csv`) |
| Mở rộng 2 thang máy *(tùy chọn)* | `core/DispatchPolicy.java`, `network/ElevatorServer.java` | Chiến lược phân việc `NearestSmartPolicy` và `LeastLoadedPolicy` qua Strategy Pattern |

---

## 3. Yêu cầu môi trường

* **Java Development Kit (JDK) 17 trở lên** (đã kiểm thử trên OpenJDK 17.0.20.1).
* Kiểm tra môi trường trước khi chạy:
  ```powershell
  java -version
  javac -version
  ```

---

## 4. Hướng dẫn biên dịch và đóng gói JAR

Đứng tại thư mục gốc dự án (`AJP201_D24_Elevator`):

```powershell
# Xóa thư mục out cũ và biên dịch toàn bộ src/
if (Test-Path out) { Remove-Item -Recurse -Force out }
New-Item -ItemType Directory -Path out | Out-Null
javac -encoding UTF-8 -d out (Get-ChildItem -Path src -Recurse -Filter *.java | ForEach-Object { $_.FullName })

# Đóng gói 2 file JAR chạy độc lập
jar cfe elevator-server.jar network.ElevatorServer -C out .
jar cfe elevator-client.jar network.PassengerClient -C out .
```

---

## 5. Hướng dẫn chạy Server và nhiều Client

### Cách 1: Chạy trực tiếp bằng file JAR (Khuyến nghị)

1. **Mở Terminal 1 – Khởi động Server:**
   ```powershell
   java -jar elevator-server.jar
   ```
2. **Mở Terminal 2, 3, 4 (tối thiểu 3 Client chạy song song):**
   ```powershell
   java -jar elevator-client.jar
   ```
   *(Hoặc chỉ định host/port tùy chọn: `java -jar elevator-client.jar 127.0.0.1 9090`)*

### Cách 2: Chạy trực tiếp từ thư mục `out/`

* Server: `java -cp out network.ElevatorServer`
* Client: `java -cp out network.PassengerClient`

### Tắt hệ thống an toàn

* Trên từng Client: gõ `QUIT` rồi nhấn Enter.
* Trên Server: nhấn `Ctrl + C` — hệ thống sẽ đóng `ServerSocket`, ngắt kết nối các Client, dừng luồng `ElevatorWorker` bằng `shutdown()`, tắt `ExecutorService`, đồng bộ xuất CSV và in báo cáo thống kê chi tiết ra màn hình.

---

## 6. Giao thức lệnh TCP

| Lệnh | Cú pháp | Mô tả |
| :--- | :--- | :--- |
| Gọi thang | `CALL <from> <to>` | Gọi thang từ tầng `<from>` đến tầng `<to>` (ví dụ: `CALL 2 7`). Trả `OK` kèm `Req#<id>` hoặc `ERROR` nếu sai tầng/cú pháp |
| Xem trạng thái | `STATUS` | Hiển thị tầng hiện tại, trạng thái, hướng đi, tập tầng chờ `TreeSet` và số Client đang kết nối |
| Xem thống kê | `STATS` | Trả kết quả thống kê từ `StatsService` (số chuyến, `waitTimeMs`/`travelTimeMs` TB-Min-Max, nhóm theo tầng gọi) |
| Thoát | `QUIT` | Đóng kết nối Client hiện tại an toàn |

> **Cơ chế thông báo đúng Client:** Server lưu ánh xạ `requestId -> ClientHandler` bằng `ConcurrentHashMap`. Khi thang tới đón hoặc tới tầng đích, thông báo `[NOTIFY]` chỉ gửi tới đúng Client đã tạo `Req#<id>` tương ứng.

---

## 7. Cấu hình nhanh trong `src/config/Config.java`

Mọi tham số hệ thống đều tập trung tại `src/config/Config.java` (sau khi sửa cần biên dịch lại):

* `PORT = 9090`: Cổng lắng nghe TCP.
* `MIN_FLOOR = 1`, `MAX_FLOOR = 10`: Phạm vi số tầng tòa nhà.
* `MAX_CLIENT_THREADS = 16`: Số luồng tối đa trong `ExecutorService`.
* `ELEVATOR_COUNT = 2`: Số thang máy (đặt về `1` để chạy chế độ 1 thang cơ bản, `2` để chạy chế độ mở rộng 2 thang).
* `FLOOR_TRAVEL_MS = 600`, `DOOR_OPEN_MS = 800`: Thời gian mô phỏng chạy mỗi tầng và mở cửa (ms).

---

## 8. Chạy bộ kiểm thử tự động & Dữ liệu đầu ra

Biên dịch và chạy kiểm thử tích hợp tổng thể (tắt Server đang chạy trước khi test để tránh trùng cổng `9090`):

```powershell
javac -encoding UTF-8 -d out (Get-ChildItem -Path src -Recurse -Filter *.java | ForEach-Object { $_.FullName }) test\Step5Test.java test\Step6Test.java
java -cp out Step5Test
java -cp out Step6Test
```

Dữ liệu xuất tự động sau mỗi phiên chạy:

* `data/state_log.csv`: Nhật ký chuyển đổi trạng thái thang theo thời gian (`timestamp,elevator_id,floor,state,direction,pending_count`).
* `data/trip_stats.csv`: Thống kê từng chuyến đi hoàn thành (`request_id,client_name,from_floor,to_floor,wait_time_ms,travel_time_ms,elevator_id`).