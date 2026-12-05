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

    public LongSummaryStatistics getWaitTimeSummary() {
        return getTripStatsSnapshot().stream()
                .collect(Collectors.summarizingLong(TripStat::waitTimeMs));
    }

    public LongSummaryStatistics getTravelTimeSummary() {
        return getTripStatsSnapshot().stream()
                .collect(Collectors.summarizingLong(TripStat::travelTimeMs));
    }

    // Nhom thong ke thoi gian cho theo tang goi (fromFloor), sap xep tang dan theo tang
    public Map<Integer, LongSummaryStatistics> getWaitStatsByFromFloor() {
        return getTripStatsSnapshot().stream()
                .collect(Collectors.groupingBy(
                        TripStat::fromFloor,
                        TreeMap::new,
                        Collectors.summarizingLong(TripStat::waitTimeMs)
                ));
    }

    // Sap xep cac chuyen di theo thoi gian cho giam dan (de sua tieu chi khi bao ve)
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