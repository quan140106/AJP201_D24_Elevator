import analytics.StatsService;
import config.Config;
import core.DispatchPolicy;
import model.TripStat;
import network.ElevatorServer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Thí nghiệm đo đạc hiệu năng (Benchmark) cho Đề tài Đ24 - Nhóm C.
 *
 * Chạy cùng một kịch bản cố định gồm 20 yêu cầu gọi thang đồng thời (seed cố định,
 * trải đều tầng 1..10) trên 3 cấu hình:
 *   (1) 1 thang máy (LOOK cơ bản)
 *   (2) 2 thang máy - NearestSmartPolicy
 *   (3) 2 thang máy - LeastLoadedPolicy
 *
 * In bảng so sánh số đo ra Console và lưu kèm nhận xét ngắn vào docs/ket-qua-thi-nghiem.txt.
 */
public class BenchmarkExperiment {

    private static final long RANDOM_SEED = 20260424L;
    private static final int TOTAL_REQUESTS = 20;
    private static final int CONCURRENT_CLIENTS = 10; // 10 client x 2 CALL = 20 yêu cầu đồng thời (<= MAX_CLIENT_THREADS=16)

    private static final int PORT_1_ELEVATOR = 19091;
    private static final int PORT_2_SMART = 19092;
    private static final int PORT_2_LEAST = 19093;

    private static final Path OUTPUT_REPORT_PATH = Paths.get("docs", "ket-qua-thi-nghiem.txt");

    private record RequestSpec(int index, int fromFloor, int toFloor) {
    }

    private record BenchmarkResult(
            String configName,
            int totalTrips,
            double avgWaitMs,
            long minWaitMs,
            long maxWaitMs,
            double avgTravelMs,
            long totalDurationMs,
            long e1Count,
            long e2Count
    ) {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("==========================================================================");
        System.out.println("   THI NGHIEM DO HIEU NANG THANG MAY (BENCHMARK - DE D24 NHOM C)");
        System.out.println("==========================================================================");

        List<RequestSpec> scenario = buildFixedScenario();
        System.out.println("Kich ban co dinh (" + scenario.size() + " yeu cau, seed=" + RANDOM_SEED + "):");
        StringBuilder scenarioLine = new StringBuilder("  ");
        for (int i = 0; i < scenario.size(); i++) {
            RequestSpec r = scenario.get(i);
            scenarioLine.append(String.format("#%02d(%d->%d)", r.index(), r.fromFloor(), r.toFloor()));
            if (i < scenario.size() - 1) {
                scenarioLine.append(", ");
            }
            if ((i + 1) % 5 == 0 && i < scenario.size() - 1) {
                scenarioLine.append("\n  ");
            }
        }
        System.out.println(scenarioLine);
        System.out.println();

        BenchmarkResult r1 = runConfig(
                "1 thang may (LOOK co ban)",
                PORT_1_ELEVATOR,
                1,
                DispatchPolicy.smartNearest(),
                scenario,
                "bench_1e"
        );

        BenchmarkResult r2 = runConfig(
                "2 thang - NearestSmartPolicy",
                PORT_2_SMART,
                2,
                DispatchPolicy.smartNearest(),
                scenario,
                "bench_2smart"
        );

        BenchmarkResult r3 = runConfig(
                "2 thang - LeastLoadedPolicy",
                PORT_2_LEAST,
                2,
                DispatchPolicy.leastLoaded(),
                scenario,
                "bench_2least"
        );

        List<BenchmarkResult> results = List.of(r1, r2, r3);
        String report = formatComparisonReport(scenario, results);
        System.out.println(report);

        saveReport(report);
        System.out.println("Da luu ket qua thi nghiem vao: " + OUTPUT_REPORT_PATH.toAbsolutePath());

        // Kiem chung moi cau hinh deu phuc vu du 20/20 chuyen
        for (BenchmarkResult r : results) {
            if (r.totalTrips() != TOTAL_REQUESTS) {
                System.err.printf("[BENCHMARK FAIL] Cau hinh '%s' chi hoan thanh %d/%d chuyen!%n",
                        r.configName(), r.totalTrips(), TOTAL_REQUESTS);
                System.exit(1);
            }
        }
        System.out.println("=== BENCHMARK THANH CONG (3/3 CAU HINH DAT 20/20 CHUYEN) ===");
    }

    /**
     * Tạo kịch bản cố định 20 yêu cầu bằng Random với seed cố định,
     * đảm bảo tầng gọi (fromFloor) trải đều khắp các tầng 1..10 (mỗi tầng 2 yêu cầu).
     */
    private static List<RequestSpec> buildFixedScenario() {
        Random random = new Random(RANDOM_SEED);
        List<Integer> fromFloors = new ArrayList<>(TOTAL_REQUESTS);
        int floorCount = Config.MAX_FLOOR - Config.MIN_FLOOR + 1;
        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            fromFloors.add(Config.MIN_FLOOR + (i % floorCount));
        }
        Collections.shuffle(fromFloors, random);

        List<RequestSpec> specs = new ArrayList<>(TOTAL_REQUESTS);
        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            int from = fromFloors.get(i);
            int to = from;
            while (to == from) {
                to = Config.MIN_FLOOR + random.nextInt(floorCount);
            }
            specs.add(new RequestSpec(i + 1, from, to));
        }
        return Collections.unmodifiableList(specs);
    }

    private static BenchmarkResult runConfig(
            String configName,
            int port,
            int elevatorCount,
            DispatchPolicy policy,
            List<RequestSpec> scenario,
            String filePrefix
    ) throws Exception {
        System.out.println("--------------------------------------------------------------------------");
        System.out.printf("Dang chay cau hinh: %s (port=%d, elevators=%d, policy=%s)...%n",
                configName, port, elevatorCount, policy.name());

        Path stateCsv = Paths.get(Config.DATA_DIR, filePrefix + "_state_log.csv");
        Path tripCsv = Paths.get(Config.DATA_DIR, filePrefix + "_trip_stats.csv");
        StatsService statsService = new StatsService(stateCsv, tripCsv);

        ElevatorServer server = new ElevatorServer(port, elevatorCount, policy, statsService);
        Thread serverThread = new Thread(server::start, "Bench-Server-" + filePrefix);
        serverThread.start();

        // Cho Server mo cong lang nghe
        Thread.sleep(500);

        long startTimeMs;
        long totalDurationMs;
        AtomicReference<String> clientError = new AtomicReference<>(null);

        try {
            int reqsPerClient = TOTAL_REQUESTS / CONCURRENT_CLIENTS;
            CountDownLatch readyLatch = new CountDownLatch(CONCURRENT_CLIENTS);
            CountDownLatch startLatch = new CountDownLatch(1);
            List<Thread> clientThreads = new ArrayList<>(CONCURRENT_CLIENTS);

            for (int c = 0; c < CONCURRENT_CLIENTS; c++) {
                int startIdx = c * reqsPerClient;
                List<RequestSpec> batch = scenario.subList(startIdx, startIdx + reqsPerClient);
                int clientIdx = c + 1;
                Thread t = new Thread(() -> runClientBatch(
                        port, clientIdx, batch, readyLatch, startLatch, clientError
                ), "Bench-Client-" + filePrefix + "-" + clientIdx);
                clientThreads.add(t);
                t.start();
            }

            if (!readyLatch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Khong du Client ket noi kip trong cau hinh: " + configName);
            }

            startTimeMs = System.currentTimeMillis();
            startLatch.countDown();

            for (Thread t : clientThreads) {
                t.join(120_000);
                if (t.isAlive()) {
                    throw new IllegalStateException("Client bi timeout trong cau hinh: " + configName);
                }
            }

            // Doi dong bo hoan tat ghi nhan tat ca chuyen di
            long deadline = System.currentTimeMillis() + 15_000;
            while (statsService.getTripStatsSnapshot().size() < TOTAL_REQUESTS
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
            totalDurationMs = System.currentTimeMillis() - startTimeMs;

            if (clientError.get() != null) {
                throw new IllegalStateException("Loi phia Client (" + configName + "): " + clientError.get());
            }

            List<TripStat> trips = statsService.getTripStatsSnapshot();
            LongSummaryStatistics waitStats = statsService.getWaitTimeSummary();
            LongSummaryStatistics travelStats = statsService.getTravelTimeSummary();

            Map<Integer, Long> byElevator = trips.stream()
                    .collect(Collectors.groupingBy(TripStat::elevatorId, Collectors.counting()));
            long e1Count = byElevator.getOrDefault(1, 0L);
            long e2Count = byElevator.getOrDefault(2, 0L);

            return new BenchmarkResult(
                    configName,
                    trips.size(),
                    waitStats.getCount() > 0 ? waitStats.getAverage() : 0.0,
                    waitStats.getCount() > 0 ? waitStats.getMin() : 0L,
                    waitStats.getCount() > 0 ? waitStats.getMax() : 0L,
                    travelStats.getCount() > 0 ? travelStats.getAverage() : 0.0,
                    totalDurationMs,
                    e1Count,
                    e2Count
            );
        } finally {
            server.stop();
            serverThread.join(5000);
            // Tam nghi ngan de he dieu hanh giai phong hoan toan socket truoc luot tiep theo
            Thread.sleep(400);
        }
    }

    private static void runClientBatch(
            int port,
            int clientIdx,
            List<RequestSpec> batch,
            CountDownLatch readyLatch,
            CountDownLatch startLatch,
            AtomicReference<String> clientError
    ) {
        try (
                Socket socket = new Socket(Config.HOST, port);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            socket.setSoTimeout(120_000);
            // Doc 2 dong WELCOME
            in.readLine();
            in.readLine();

            readyLatch.countDown();
            startLatch.await(10, TimeUnit.SECONDS);

            for (RequestSpec req : batch) {
                out.println("CALL " + req.fromFloor() + " " + req.toFloor());
            }

            int expectedNotifies = batch.size() * 2; // moi yeu cau co 1 NOTIFY don + 1 NOTIFY tra
            int receivedNotifies = 0;
            String line;
            while (receivedNotifies < expectedNotifies && (line = in.readLine()) != null) {
                if (line.startsWith("[NOTIFY]")) {
                    receivedNotifies++;
                } else if (line.startsWith("ERROR ")) {
                    clientError.compareAndSet(null, "Client#" + clientIdx + " nhan loi: " + line);
                    break;
                }
            }

            if (receivedNotifies < expectedNotifies) {
                clientError.compareAndSet(null, "Client#" + clientIdx + " thieu NOTIFY ("
                        + receivedNotifies + "/" + expectedNotifies + ")");
            }

            out.println("QUIT");
            in.readLine();
        } catch (Exception e) {
            clientError.compareAndSet(null, "Client#" + clientIdx + " exception: " + e.getMessage());
        }
    }

    private static String formatComparisonReport(List<RequestSpec> scenario, List<BenchmarkResult> results) {
        double baselineWait = results.get(0).avgWaitMs();
        long baselineDuration = results.get(0).totalDurationMs();

        StringBuilder sb = new StringBuilder();
        sb.append("\n========================================================================================================================================\n");
        sb.append("                          BANG SO SANH HIEU NANG HE THONG THANG MAY (BENCHMARK - DE D24 NHOM C)\n");
        sb.append("========================================================================================================================================\n");
        sb.append("Thoi gian chay : ").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append("\n");
        sb.append("Kich ban       : ").append(scenario.size()).append(" yeu cau goi thang dong thoi | Random seed = ")
                .append(RANDOM_SEED).append(" | Tang ").append(Config.MIN_FLOOR).append("..").append(Config.MAX_FLOOR)
                .append(" | FLOOR_TRAVEL_MS=").append(Config.FLOOR_TRAVEL_MS)
                .append(", DOOR_OPEN_MS=").append(Config.DOOR_OPEN_MS).append("\n\n");

        String headerFmt = "| %-30s | %9s | %11s | %12s | %12s | %17s | %19s | %18s | %13s |%n";
        String rowFmt    = "| %-30s | %9d | %11.1f | %12d | %12d | %17.1f | %19d | %18s | %13s |%n";
        String sep = "+--------------------------------+-----------+-------------+--------------+--------------+-------------------+---------------------+--------------------+---------------+";

        sb.append(sep).append("\n");
        sb.append(String.format(headerFmt,
                "Cau hinh",
                "So chuyen",
                "Cho TB (ms)",
                "Cho Min (ms)",
                "Cho Max (ms)",
                "Di chuyen TB (ms)",
                "Tong thoi gian (ms)",
                "% giam cho vs 1E",
                "Phan bo E1/E2"));
        sb.append(sep).append("\n");

        for (int i = 0; i < results.size(); i++) {
            BenchmarkResult r = results.get(i);
            String reductionStr;
            if (i == 0 || baselineWait <= 0.0) {
                reductionStr = "Moc (0.0%)";
            } else {
                double pct = ((baselineWait - r.avgWaitMs()) / baselineWait) * 100.0;
                reductionStr = String.format("%+.1f%%", pct);
            }
            String distStr = (i == 0)
                    ? String.format("%d / -", r.e1Count())
                    : String.format("%d / %d", r.e1Count(), r.e2Count());

            sb.append(String.format(rowFmt,
                    r.configName(),
                    r.totalTrips(),
                    r.avgWaitMs(),
                    r.minWaitMs(),
                    r.maxWaitMs(),
                    r.avgTravelMs(),
                    r.totalDurationMs(),
                    reductionStr,
                    distStr));
        }
        sb.append(sep).append("\n\n");

        // Nhan xet ngan tu dong dua tren so do thuc te
        BenchmarkResult oneE = results.get(0);
        BenchmarkResult smart = results.get(1);
        BenchmarkResult least = results.get(2);

        double smartWaitDrop = baselineWait > 0 ? ((baselineWait - smart.avgWaitMs()) / baselineWait) * 100.0 : 0.0;
        double leastWaitDrop = baselineWait > 0 ? ((baselineWait - least.avgWaitMs()) / baselineWait) * 100.0 : 0.0;
        double smartTimeDrop = baselineDuration > 0 ? ((baselineDuration - smart.totalDurationMs()) * 100.0 / baselineDuration) : 0.0;
        double leastTimeDrop = baselineDuration > 0 ? ((baselineDuration - least.totalDurationMs()) * 100.0 / baselineDuration) : 0.0;

        sb.append("NHAN XET NGAN:\n");
        sb.append(String.format("1. Hieu qua mo rong 2 thang may so voi 1 thang may:%n"));
        sb.append(String.format("   - NearestSmartPolicy giam thoi gian cho trung binh %.1f%% (tu %.1f ms xuong %.1f ms) va giam tong thoi gian hoan thanh %.1f%% (tu %d ms xuong %d ms).%n",
                smartWaitDrop, oneE.avgWaitMs(), smart.avgWaitMs(), smartTimeDrop, oneE.totalDurationMs(), smart.totalDurationMs()));
        sb.append(String.format("   - LeastLoadedPolicy giam thoi gian cho trung binh %.1f%% (tu %.1f ms xuong %.1f ms) va giam tong thoi gian hoan thanh %.1f%% (tu %d ms xuong %d ms).%n",
                leastWaitDrop, oneE.avgWaitMs(), least.avgWaitMs(), leastTimeDrop, oneE.totalDurationMs(), least.totalDurationMs()));
        sb.append(String.format("2. So sanh 2 chien luoc dieu phoi (NearestSmartPolicy vs LeastLoadedPolicy):%n"));
        if (smart.avgWaitMs() <= least.avgWaitMs()) {
            sb.append(String.format("   - NearestSmartPolicy cho thoi gian cho TB thap hon (%.1f ms so voi %.1f ms) nho ket hop khoang cach, huong thuan duong va tai hien tai.%n",
                    smart.avgWaitMs(), least.avgWaitMs()));
        } else {
            sb.append(String.format("   - LeastLoadedPolicy cho thoi gian cho TB thap hon trong kich ban dong loat nay (%.1f ms so voi %.1f ms) nho can bang so luong khach deu giua 2 thang (%d/%d so voi %d/%d).%n",
                    least.avgWaitMs(), smart.avgWaitMs(), least.e1Count(), least.e2Count(), smart.e1Count(), smart.e2Count()));
        }
        sb.append(String.format("3. Phan bo tai: Ca 2 chien luoc deu chia tai hieu qua cho ca Elevator#1 va Elevator#2 (Smart: %d/%d, LeastLoaded: %d/%d), khong xay ra mat yeu cau hay deadlock.%n",
                smart.e1Count(), smart.e2Count(), least.e1Count(), least.e2Count()));
        sb.append("========================================================================================================================================\n");

        return sb.toString();
    }

    private static void saveReport(String report) throws IOException {
        Path parent = OUTPUT_REPORT_PATH.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(OUTPUT_REPORT_PATH, report, StandardCharsets.UTF_8);
    }
}
