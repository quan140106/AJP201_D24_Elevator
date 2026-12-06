package analytics;

import config.Config;
import model.StateLog;
import model.TripStat;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class StatsService {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private static final String STATE_LOG_HEADER =
            "timestamp,elevator_id,floor,state,direction,pending_count";

    private static final String TRIP_STATS_HEADER =
            "request_id,client_name,from_floor,to_floor,wait_time_ms,travel_time_ms,elevator_id";

    private final Path stateLogPath;
    private final Path tripStatsPath;
    private final List<StateLog> stateLogs;
    private final List<TripStat> tripStats;

    public StatsService() {
        this(Paths.get(Config.STATE_LOG_CSV), Paths.get(Config.TRIP_STATS_CSV));
    }

    public StatsService(Path stateLogPath, Path tripStatsPath) {
        this.stateLogPath = stateLogPath;
        this.tripStatsPath = tripStatsPath;
        this.stateLogs = new ArrayList<>();
        this.tripStats = new ArrayList<>();
        initCsvFiles();
    }

    // Khoi tao thu muc data va ghi dong tieu de CSV moi cho phien chay
    private synchronized void initCsvFiles() {
        try {
            ensureParentDir(stateLogPath);
            ensureParentDir(tripStatsPath);

            try (BufferedWriter writer = Files.newBufferedWriter(
                    stateLogPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                writer.write(STATE_LOG_HEADER);
                writer.newLine();
            }

            try (BufferedWriter writer = Files.newBufferedWriter(
                    tripStatsPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                writer.write(TRIP_STATS_HEADER);
                writer.newLine();
            }
        } catch (IOException e) {
            System.err.println("[STATS ERROR] Khong the khoi tao tep CSV: " + e.getMessage());
        }
    }

    private void ensureParentDir(Path filePath) throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    // Ghi nhan thay doi trang thai thang va luu ngay vao state_log.csv
    public synchronized void recordStateLog(StateLog log) {
        if (log == null) {
            return;
        }
        stateLogs.add(log);
        appendLine(stateLogPath, formatStateLogCsv(log));
    }

    // Ghi nhan chuyen di hoan thanh va luu ngay vao trip_stats.csv
    public synchronized void recordTripStat(TripStat stat) {
        if (stat == null) {
            return;
        }
        tripStats.add(stat);
        appendLine(tripStatsPath, formatTripStatCsv(stat));
    }

    private void appendLine(Path filePath, String line) {
        try (BufferedWriter writer = Files.newBufferedWriter(
                filePath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND)) {
            writer.write(line);
            writer.newLine();
        } catch (IOException e) {
            System.err.println("[STATS ERROR] Khong the ghi tep " + filePath + ": " + e.getMessage());
        }
    }

    // Xuat lai toan bo du lieu tu bo nho ra 2 tep CSV (dam bao dong bo khi tat Server)
    public synchronized void exportAllToCsv() {
        try {
            ensureParentDir(stateLogPath);
            ensureParentDir(tripStatsPath);

            try (BufferedWriter writer = Files.newBufferedWriter(
                    stateLogPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                writer.write(STATE_LOG_HEADER);
                writer.newLine();
                for (StateLog log : stateLogs) {
                    writer.write(formatStateLogCsv(log));
                    writer.newLine();
                }
            }

            try (BufferedWriter writer = Files.newBufferedWriter(
                    tripStatsPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                writer.write(TRIP_STATS_HEADER);
                writer.newLine();
                for (TripStat stat : tripStats) {
                    writer.write(formatTripStatCsv(stat));
                    writer.newLine();
                }
            }
        } catch (IOException e) {
            System.err.println("[STATS ERROR] Khong the xuat CSV: " + e.getMessage());
        }
    }

    public List<String> readStateLogCsv() throws IOException {
        return Files.readAllLines(stateLogPath, StandardCharsets.UTF_8);
    }

    public List<String> readTripStatsCsv() throws IOException {
        return Files.readAllLines(tripStatsPath, StandardCharsets.UTF_8);
    }

    public synchronized List<StateLog> getStateLogsSnapshot() {
        return List.copyOf(stateLogs);
    }

    public synchronized List<TripStat> getTripStatsSnapshot() {
        return List.copyOf(tripStats);
    }

    public Path getStateLogPath() {
        return stateLogPath;
    }

    public Path getTripStatsPath() {
        return tripStatsPath;
    }

    // ================== THONG KE BANG JAVA STREAMS & COLLECTORS ==================

    /**
     * Tính thống kê tổng hợp thời gian chờ (waitTimeMs) trên toàn bộ N chuyến đi đã hoàn thành.
     *
     * Các công thức bên trong LongSummaryStatistics (với x_i = waitTimeMs của chuyến thứ i):
     * - count   : N (tổng số chuyến đi)
     * - sum     : tổng(x_i) với i = 1..N (tổng thời gian chờ, đơn vị ms)
     * - average : sum / N nếu N > 0, ngược lại = 0.0 (thời gian chờ trung bình, đơn vị ms)
     * - min     : min(x_1, ..., x_N) (thời gian chờ ngắn nhất, đơn vị ms)
     * - max     : max(x_1, ..., x_N) (thời gian chờ lâu nhất, đơn vị ms)
     */
    public LongSummaryStatistics getWaitTimeSummary() {
        // [Java Streams] Tạo stream từ bản sao snapshot (an toàn đa luồng) và gom thống kê
        // count/sum/min/max/average trong 1 lượt duyệt bằng Collectors.summarizingLong().
        return getTripStatsSnapshot().stream()
                .collect(Collectors.summarizingLong(TripStat::waitTimeMs));
    }

    /**
     * Tính thống kê tổng hợp thời gian di chuyển (travelTimeMs) trên toàn bộ N chuyến đi.
     *
     * Các công thức bên trong LongSummaryStatistics (với y_i = travelTimeMs của chuyến thứ i):
     * - count   : N (tổng số chuyến đi)
     * - sum     : tổng(y_i) với i = 1..N (tổng thời gian di chuyển, đơn vị ms)
     * - average : sum / N nếu N > 0, ngược lại = 0.0 (thời gian di chuyển trung bình, đơn vị ms)
     * - min     : min(y_1, ..., y_N) (thời gian di chuyển ngắn nhất, đơn vị ms)
     * - max     : max(y_1, ..., y_N) (thời gian di chuyển lâu nhất, đơn vị ms)
     */
    public LongSummaryStatistics getTravelTimeSummary() {
        // [Java Streams] Dùng method reference TripStat::travelTimeMs kết hợp Collectors.summarizingLong()
        // để tổng hợp thời gian di chuyển (avg, min, max, count) mà không cần viết vòng lặp thủ công.
        return getTripStatsSnapshot().stream()
                .collect(Collectors.summarizingLong(TripStat::travelTimeMs));
    }

    /**
     * Nhóm thống kê thời gian chờ (waitTimeMs) theo từng tầng gọi (fromFloor), sắp xếp tăng dần theo tầng.
     *
     * Với mỗi tầng f (nhóm có N_f chuyến đi xuất phát từ tầng f):
     * - count   : N_f (số chuyến gọi từ tầng f)
     * - average : (tổng waitTimeMs tại tầng f) / N_f (thời gian chờ trung bình tại tầng f, đơn vị ms)
     * - min/max : thời gian chờ ngắn nhất / lâu nhất tại tầng f (đơn vị ms)
     */
    public Map<Integer, LongSummaryStatistics> getWaitStatsByFromFloor() {
        // [Java Streams] Dùng Collectors.groupingBy() 3 tham số:
        // 1. Classifier (TripStat::fromFloor): gom các chuyến đi theo tầng gọi.
        // 2. Map factory (TreeMap::new): giữ các tầng kết quả được sắp xếp tăng dần.
        // 3. Downstream collector (summarizingLong): tính count/avg/min/max waitTimeMs cho từng tầng.
        return getTripStatsSnapshot().stream()
                .collect(Collectors.groupingBy(
                        TripStat::fromFloor,
                        TreeMap::new,
                        Collectors.summarizingLong(TripStat::waitTimeMs)
                ));
    }

    // [Java Streams] Sắp xếp danh sách chuyến đi theo waitTimeMs giảm dần bằng Stream.sorted()
    // với Comparator.comparingLong(...).reversed(), trả về List bất biến qua .toList() (Java 16+).
    public List<TripStat> getTripsSortedByWaitTimeDesc() {
        return getTripStatsSnapshot().stream()
                .sorted(Comparator.comparingLong(TripStat::waitTimeMs).reversed())
                .toList();
    }

    // Chuoi 1 dong gon gang de tra ve cho lenh STATS qua TCP
    public String getCompactSummary() {
        List<TripStat> trips = getTripStatsSnapshot();
        int logCount = getStateLogsSnapshot().size();

        if (trips.isEmpty()) {
            return String.format("Chua co chuyen di nao hoan thanh. (StateLogs=%d)", logCount);
        }

        LongSummaryStatistics waitSummary = trips.stream()
                .collect(Collectors.summarizingLong(TripStat::waitTimeMs));

        LongSummaryStatistics travelSummary = trips.stream()
                .collect(Collectors.summarizingLong(TripStat::travelTimeMs));

        Map<Integer, LongSummaryStatistics> byFloor = trips.stream()
                .collect(Collectors.groupingBy(
                        TripStat::fromFloor,
                        TreeMap::new,
                        Collectors.summarizingLong(TripStat::waitTimeMs)
                ));

        // [Java Streams] Chuyển từng entry (tầng -> thống kê) thành chuỗi định dạng ngắn bằng map()
        // rồi nối tất cả thành 1 dòng duy nhất bằng Collectors.joining(", ").
        String floorPart = byFloor.entrySet().stream()
                .map(entry -> String.format("T%d:%d chuyen(cho TB %.0fms)",
                        entry.getKey(), entry.getValue().getCount(), entry.getValue().getAverage()))
                .collect(Collectors.joining(", "));

        return String.format(
                "Trips=%d | StateLogs=%d | Wait(ms)[avg=%.1f, min=%d, max=%d] | Travel(ms)[avg=%.1f, min=%d, max=%d] | TheoTangGoi=[%s]",
                waitSummary.getCount(),
                logCount,
                waitSummary.getAverage(),
                waitSummary.getMin(),
                waitSummary.getMax(),
                travelSummary.getAverage(),
                travelSummary.getMin(),
                travelSummary.getMax(),
                floorPart
        );
    }

    // Bao cao chi tiet nhieu dong (in ra console Server khi tat hoac khi kiem thu)
    public String formatDetailedReport() {
        List<TripStat> trips = getTripStatsSnapshot();
        int logCount = getStateLogsSnapshot().size();
        StringBuilder sb = new StringBuilder();
        sb.append("\n================ BAO CAO THONG KE THANG MAY ================\n");
        sb.append("Tong so ban ghi trang thai (StateLog): ").append(logCount).append("\n");
        sb.append("Tong so chuyen di hoan thanh (TripStat): ").append(trips.size()).append("\n");

        if (trips.isEmpty()) {
            sb.append("Chua co du lieu chuyen di.\n");
            sb.append("============================================================\n");
            return sb.toString();
        }

        LongSummaryStatistics waitSummary = getWaitTimeSummary();
        LongSummaryStatistics travelSummary = getTravelTimeSummary();

        sb.append(String.format("Thoi gian CHO (waitTimeMs)      : TB=%.1f ms | Min=%d ms | Max=%d ms%n",
                waitSummary.getAverage(), waitSummary.getMin(), waitSummary.getMax()));
        sb.append(String.format("Thoi gian DI CHUYEN (travelMs)  : TB=%.1f ms | Min=%d ms | Max=%d ms%n",
                travelSummary.getAverage(), travelSummary.getMin(), travelSummary.getMax()));

        sb.append("\n--- Thong ke thoi gian cho theo tang goi (fromFloor) ---\n");
        Map<Integer, LongSummaryStatistics> byFloor = getWaitStatsByFromFloor();
        for (Map.Entry<Integer, LongSummaryStatistics> entry : byFloor.entrySet()) {
            LongSummaryStatistics s = entry.getValue();
            sb.append(String.format("  Tang %2d: %d chuyen | Cho TB=%.1f ms | Min=%d ms | Max=%d ms%n",
                    entry.getKey(), s.getCount(), s.getAverage(), s.getMin(), s.getMax()));
        }

        sb.append("\n--- Danh sach chuyen di (sap xep theo waitTimeMs giam dan) ---\n");
        for (TripStat t : getTripsSortedByWaitTimeDesc()) {
            sb.append(String.format("  Req#%d (%s): %d -> %d | wait=%d ms | travel=%d ms | Elevator#%d%n",
                    t.requestId(), t.clientName(), t.fromFloor(), t.toFloor(),
                    t.waitTimeMs(), t.travelTimeMs(), t.elevatorId()));
        }

        sb.append("CSV StateLog : ").append(stateLogPath.toAbsolutePath()).append("\n");
        sb.append("CSV TripStats: ").append(tripStatsPath.toAbsolutePath()).append("\n");
        sb.append("============================================================\n");
        return sb.toString();
    }

    private String formatStateLogCsv(StateLog log) {
        return String.format("%s,%d,%d,%s,%s,%d",
                log.timestamp().format(TIME_FORMATTER),
                log.elevatorId(),
                log.floor(),
                log.state(),
                log.direction(),
                log.pendingCount());
    }

    private String formatTripStatCsv(TripStat stat) {
        String safeClient = stat.clientName().replace(",", " ");
        return String.format("%d,%s,%d,%d,%d,%d,%d",
                stat.requestId(),
                safeClient,
                stat.fromFloor(),
                stat.toFloor(),
                stat.waitTimeMs(),
                stat.travelTimeMs(),
                stat.elevatorId());
    }
}