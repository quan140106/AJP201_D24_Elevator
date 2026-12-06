import analytics.StatsService;
import config.Config;
import core.DispatchPolicy;
import model.TripStat;
import network.ElevatorServer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

public class StressBenchmarkTest {

    private record BenchmarkResult(
            String policyName,
            int totalTrips,
            long elapsedMs,
            double avgWaitMs,
            long maxWaitMs,
            double avgTravelMs,
            long elevator1Trips,
            long elevator2Trips,
            boolean noDeadlock
    ) {
    }

    // Kich ban co dinh gom 10 hanh khach goi dong thoi nhieu tang & nguoc chieu nhau
    private static final int[][] SCENARIO_CALLS = {
            {1, 9}, {2, 8}, {9, 1}, {8, 2}, {3, 7},
            {7, 3}, {4, 10}, {10, 4}, {2, 6}, {6, 1}
    };

    public static void main(String[] args) throws Exception {
        System.out.println("=== BENCHMARK SO SANH 2 CHIEN LUOC PHAN VIEC (10 CLIENT DONG THOI / 2 THANG) ===");

        BenchmarkResult smart = runScenario(Config.PORT + 1, DispatchPolicy.smartNearest());
        BenchmarkResult least = runScenario(Config.PORT + 2, DispatchPolicy.leastLoaded());

        System.out.println("\n========================= BANG SO SANH HIEU NANG =========================");
        System.out.printf("%-22s | %-7s | %-9s | %-11s | %-9s | %-11s | %-10s%n",
                "Chien luoc", "Chuyen", "Tong (ms)", "Cho TB (ms)", "Cho Max", "Phan bo E1/E2", "Deadlock");
        System.out.println("--------------------------------------------------------------------------");
        printRow(smart);
        printRow(least);
        System.out.println("==========================================================================");

        boolean ok = smart.totalTrips() == SCENARIO_CALLS.length
                && least.totalTrips() == SCENARIO_CALLS.length
                && smart.noDeadlock()
                && least.noDeadlock()
                && smart.elevator1Trips() > 0 && smart.elevator2Trips() > 0
                && least.elevator1Trips() > 0 && least.elevator2Trips() > 0;

        if (ok) {
            System.out.println("=== BENCHMARK HOAN TAT THANH CONG (CA 2 CHIEN LUOC DEU DAT) ===");
        } else {
            System.out.println("=== BENCHMARK CHUA DAT YEU CAU, CAN KIEM TRA LAI ===");
            System.exit(1);
        }
    }

    private static BenchmarkResult runScenario(int port, DispatchPolicy policy) throws Exception {
        Path tmpDir = Files.createTempDirectory("elevator_bench_" + policy.name() + "_");
        StatsService statsService = new StatsService(
                tmpDir.resolve("state_log.csv"),
                tmpDir.resolve("trip_stats.csv")
        );

        ElevatorServer server = new ElevatorServer(port, 2, policy, statsService);
        Thread serverThread = new Thread(server::start, "Bench-Server-" + policy.name());
        serverThread.start();
        Thread.sleep(400);

        long startNs = System.nanoTime();
        boolean noDeadlock;
        try {
            CountDownLatch ready = new CountDownLatch(SCENARIO_CALLS.length);
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> clients = new ArrayList<>();

            for (int i = 0; i < SCENARIO_CALLS.length; i++) {
                int from = SCENARIO_CALLS[i][0];
                int to = SCENARIO_CALLS[i][1];
                Thread t = new Thread(() -> runSingleClient(port, from, to, ready, go),
                        "Bench-Client-" + (i + 1));
                clients.add(t);
                t.start();
            }

            ready.await(5, TimeUnit.SECONDS);
            go.countDown();

            for (Thread t : clients) {
                t.join(45000);
            }
            Thread.sleep(300);

            ThreadMXBean mx = ManagementFactory.getThreadMXBean();
            long[] deadlocked = mx.findDeadlockedThreads();
            noDeadlock = (deadlocked == null || deadlocked.length == 0);
        } finally {
            server.stop();
            serverThread.join(3000);
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        List<TripStat> trips = statsService.getTripStatsSnapshot();
        LongSummaryStatistics waitStats = statsService.getWaitTimeSummary();
        LongSummaryStatistics travelStats = statsService.getTravelTimeSummary();

        Map<Integer, Long> byElevator = trips.stream()
                .collect(Collectors.groupingBy(TripStat::elevatorId, Collectors.counting()));

        return new BenchmarkResult(
                policy.name(),
                trips.size(),
                elapsedMs,
                waitStats.getAverage(),
                waitStats.getMax(),
                travelStats.getAverage(),
                byElevator.getOrDefault(1, 0L),
                byElevator.getOrDefault(2, 0L),
                noDeadlock
        );
    }

    private static void runSingleClient(int port, int from, int to, CountDownLatch ready, CountDownLatch go) {
        try (
                Socket socket = new Socket(Config.HOST, port);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            socket.setSoTimeout(40000);
            in.readLine(); // WELCOME
            in.readLine(); // Lenh ho tro

            ready.countDown();
            go.await(5, TimeUnit.SECONDS);

            out.println("CALL " + from + " " + to);
            int notifyCount = 0;
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("[NOTIFY]")) {
                    notifyCount++;
                    if (notifyCount >= 2) {
                        break;
                    }
                }
            }
            out.println("QUIT");
            in.readLine();
        } catch (Exception e) {
            System.err.println("[BENCH CLIENT ERROR] " + e.getMessage());
        }
    }

    private static void printRow(BenchmarkResult r) {
        System.out.printf("%-22s | %2d/%-4d | %9d | %11.1f | %9d | %5d / %-5d | %-10s%n",
                r.policyName(),
                r.totalTrips(),
                SCENARIO_CALLS.length,
                r.elapsedMs(),
                r.avgWaitMs(),
                r.maxWaitMs(),
                r.elevator1Trips(),
                r.elevator2Trips(),
                r.noDeadlock() ? "KHONG" : "CO");
    }
}
