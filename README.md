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
├── test/
│   ├── Step1Test.java                # Kiểm thử từng giai đoạn (Step1Test -> Step6Test)
│   ├── ...
│   └── BenchmarkExperiment.java      # Thí nghiệm đo hiệu năng 3 cấu hình (20 yêu cầu đồng thời)
├── data/                             # Thư mục tự sinh chứa state_log.csv và trip_stats.csv
├── docs/                             # Kết quả kiểm thử (ket-qua-kiem-thu.txt) và benchmark (ket-qua-thi-nghiem.txt)
├── donggoi.bat                       # Biên dịch UTF-8 và đóng gói 2 file JAR
├── chay-server.bat                   # Khởi chạy Server (hỗ trợ [port] [elevatorCount] [smart|least])
├── chay-client.bat                   # Khởi chạy Client (hỗ trợ [host] [port])
├── kiemthu.bat                       # Chạy toàn bộ bộ test (Step5/6 x3) + BenchmarkExperiment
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

### Cách 0: Chạy nhanh bằng 4 file `.bat` (Windows CMD / PowerShell – Khuyến nghị)

1. **Đóng gói lại toàn bộ dự án ra 2 file JAR:**
   ```cmd
   donggoi.bat
   ```
2. **Mở Terminal 1 – Khởi động Server (có hỗ trợ tham số dòng lệnh `[port] [elevatorCount] [policy]`):**
   * Mặc định (cổng `9090`, `2` thang máy, chiến lược `NearestSmartPolicy`):
     ```cmd
     chay-server.bat
     ```
   * Chuyển sang **1 thang máy** (LOOK cơ bản):
     ```cmd
     chay-server.bat 9090 1 smart
     ```
   * Chuyển sang **2 thang máy – chiến lược `NearestSmartPolicy`**:
     ```cmd
     chay-server.bat 9090 2 smart
     ```
   * Chuyển sang **2 thang máy – chiến lược `LeastLoadedPolicy`**:
     ```cmd
     chay-server.bat 9090 2 least
     ```
   *(Các file `.bat` sẽ tự gọi `donggoi.bat` nếu chưa có file `.jar`. Bạn cũng có thể truyền trực tiếp tham số tương tự khi chạy `java -jar elevator-server.jar <port> <elevatorCount> <smart|least>`.)*
3. **Mở Terminal 2, 3, 4 – Khởi động nhiều Client song song:**
   ```cmd
   chay-client.bat
   ```
   *(Hoặc chỉ định host/port: `chay-client.bat 127.0.0.1 9090`)*

### Cách 1: Chạy trực tiếp bằng file JAR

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

### Cách 3: Chạy đồng thời 1 Server và nhiều Client trên IDE

* **IntelliJ IDEA:**
  1. Mở thư mục dự án, đánh dấu thư mục `src` là **Sources Root** (*chuột phải vào `src` -> Mark Directory as -> Sources Root*).
  2. Mở `src/network/ElevatorServer.java` và nhấn **Run** để khởi động Server.
  3. Mở `src/network/PassengerClient.java` -> vào **Run -> Edit Configurations... -> chọn `PassengerClient` -> Modify options -> tick chọn `Allow multiple instances`** -> nhấn **OK**.
  4. Nhấn **Run `PassengerClient`** nhiều lần (2–4 lần); mỗi lần chạy sẽ mở một tab Console độc lập tương ứng với 1 hành khách (`Client-1`, `Client-2`, `Client-3`...).
* **VS Code (Java Extension Pack):**
  1. Mở thư mục dự án trong VS Code.
  2. Nhấn **Run** ngay trên hàm `main` của `src/network/ElevatorServer.java` (mở Terminal 1).
  3. Mở thêm nhiều Terminal mới (**Terminal -> New Terminal**) hoặc nhấn **Run** nhiều lần trên `src/network/PassengerClient.java` để tạo nhiều cửa sổ Client chạy song song.

### Kịch bản thử nghiệm nhanh (1 Server + 3 Client)

1. **Terminal 1 (Server):** chạy `ElevatorServer`, thấy log lắng nghe tại `127.0.0.1:9090` với 2 thang máy và chiến lược `NearestSmartPolicy`.
2. **Terminal 2 (`Client-1`):** gõ `CALL 2 8` -> Server điều phối 1 thang đi đón tại tầng 2 và đưa lên tầng 8.
3. **Terminal 3 (`Client-2`):** ngay sau đó gõ `CALL 5 1` -> Server ưu tiên giao cho thang còn lại (hoặc thang tối ưu hơn theo `NearestSmartPolicy`).
4. **Terminal 4 (`Client-3`):** gõ `CALL 3 9` (cùng chiều lên với `Client-1`), sau đó gõ `STATUS` để quan sát `UpStops`/`DownStops` của từng thang và `STATS` sau khi các chuyến hoàn thành.
5. Quan sát thông báo `[NOTIFY]` trả về đúng cửa sổ Client tương ứng khi thang đến đón và đến tầng đích.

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

## 8. Chạy bộ kiểm thử tự động, Benchmark & Dữ liệu đầu ra

### Cách nhanh nhất (chạy toàn bộ kiểm thử + Benchmark bằng 1 lệnh)

Đóng mọi Server đang chạy trên cổng `9090` rồi chạy:

```cmd
kiemthu.bat
```

Script sẽ tự động biên dịch toàn bộ `src/` và `test/`, chạy lần lượt `Step1Test`, `Step2Test`, `Step4Test`, `Step5Test` (lặp 3 lần), `Step6Test` (lặp 3 lần) và `BenchmarkExperiment`, lưu toàn bộ log vào `docs/ket-qua-kiem-thu.txt` và in tổng kết `DAT` hoặc `HONG`.

### Chạy riêng thí nghiệm đo hiệu năng (`BenchmarkExperiment`)

```powershell
javac -encoding UTF-8 -d out (Get-ChildItem -Path src -Recurse -Filter *.java | ForEach-Object { $_.FullName }) test\BenchmarkExperiment.java
java -cp out BenchmarkExperiment
```

`BenchmarkExperiment` chạy cùng một kịch bản cố định 20 yêu cầu đồng thời (seed cố định, trải đều tầng `1..10`) trên 3 cấu hình (`1 thang`, `2 thang - NearestSmartPolicy`, `2 thang - LeastLoadedPolicy`), in bảng so sánh và lưu kết quả kèm nhận xét vào `docs/ket-qua-thi-nghiem.txt`.

### Chạy từng bài kiểm thử tích hợp thủ công

```powershell
javac -encoding UTF-8 -d out (Get-ChildItem -Path src -Recurse -Filter *.java | ForEach-Object { $_.FullName }) test\Step5Test.java test\Step6Test.java
java -cp out Step5Test
java -cp out Step6Test
```

Dữ liệu xuất tự động sau mỗi phiên chạy:

* `data/state_log.csv`: Nhật ký chuyển đổi trạng thái thang theo thời gian (`timestamp,elevator_id,floor,state,direction,pending_count`).
* `data/trip_stats.csv`: Thống kê từng chuyến đi hoàn thành (`request_id,client_name,from_floor,to_floor,wait_time_ms,travel_time_ms,elevator_id`).
* `docs/ket-qua-thi-nghiem.txt`: Bảng số đo hiệu năng và nhận xét của `BenchmarkExperiment`.
* `docs/ket-qua-kiem-thu.txt`: Nhật ký toàn bộ quá trình kiểm thử từ `kiemthu.bat`.