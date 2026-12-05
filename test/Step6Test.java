import analytics.StatsService;
import config.Config;
import core.DispatchPolicy;
import core.ElevatorController;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class Step6Test {

    private static final Pattern REQ_ID_PATTERN = Pattern.compile("Req#(\\d+)");

    private static final class ClientResult {
        final String label;
        final int fromFloor;
        final int toFloor;
        String requestId;
        final List<String> notifies = Collections.synchronizedList(new ArrayList<>());
        String error;

        ClientResult(String label, int fromFloor, int toFloor) {
            this.label = label;
            this.fromFloor = fromFloor;
            this.toFloor = toFloor;
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== KIEM THU BUOC 6: MO RONG 2 THANG MAY & DISPATCH POLICY ===");

        // 1. Kiem thu truc tiep 2 chien luoc DispatchPolicy
        AtomicLong gen = new AtomicLong(1L);
        ElevatorController e1 = new ElevatorController(1, gen);
        ElevatorController e2 = new ElevatorController(2, gen);
        e1.submitRequest("Preload", 1, 8); // E1 co tai = 1, E2 dang IDLE tai = 0

        List<ElevatorController> pair = List.of(e1, e2);
        ElevatorController smartPick = DispatchPolicy.smartNearest().selectElevator(pair, 2, 7);
        ElevatorController leastPick = DispatchPolicy.leastLoaded().selectElevator(pair, 2, 7);
        boolean tc1PolicyLogic = (smartPick.getElevatorId() == 2) && (leastPick.getElevatorId() == 2);
        System.out.printf("[TC1] Policy chon thang: Smart=%d, LeastLoaded=%d -> %s%n",
                smartPick.getElevatorId(), leastPick.getElevatorId(), tc1PolicyLogic ? "PASS" : "FAIL");

        // 2. Kiem thu End-to-End TCP voi 2 thang may + 6 Client dong thoi
        ElevatorServer server = new ElevatorServer(
                Config.PORT,
                2,
                DispatchPolicy.smartNearest(),
                new StatsService()
        );
        Thread serverThread = new Thread(server::start, "Step6-Server-2Elevators");
        serverThread.start();
        Thread.sleep(500);

        boolean tc2AllServed = false;
        boolean tc3BothElevatorsWorked = false;
        boolean tc4TargetedNotify = false;
        boolean tc5StatusShowsTwo = false;
        boolean tc6NoDeadlockAndCsv = false;

        try {
            List<ClientResult> clients = List.of(
                    new ClientResult("C1", 1, 8),
                    new ClientResult("C2", 2, 7),
                    new ClientResult("C3", 9, 2),
                    new ClientResult("C4", 8, 1),
                    new ClientResult("C5", 3, 9),
                    new ClientResult("C6", 7, 3)
            );

            CountDownLatch readyLatch = new CountDownLatch(clients.size());
            CountDownLatch startLatch = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();

            for (ClientResult cr : clients) {
                Thread t = new Thread(() -> runClient(cr, readyLatch, startLatch), cr.label);
                threads.add(t);
                t.start();
            }

            readyLatch.await(5, TimeUnit.SECONDS);
            startLatch.countDown();

            for (Thread t : threads) {
                t.join(30000);
            }
            Thread.sleep(500);

            List<TripStat> trips = server.getStatsService().getTripStatsSnapshot();
            tc2AllServed = trips.size() == 6;

            // Dung Java Streams dem so chuyen moi thang phuc vu
            Map<Integer, Long> tripsByElevator = trips.stream()
                    .collect(Collectors.groupingBy(TripStat::elevatorId, Collectors.counting()));
            long e1Count = tripsByElevator.getOrDefault(1, 0L);
            long e2Count = tripsByElevator.getOrDefault(2, 0L);
            tc3BothElevatorsWorked = (e1Count > 0) && (e2Count > 0) && (e1Count + e2Count == 6);
            System.out.printf("\n[PHAN BO TAI] Elevator#1=%d chuyen | Elevator#2=%d chuyen%n", e1Count, e2Count);

            boolean allMatched = true;
            for (ClientResult cr : clients) {
                boolean ok = cr.error == null
                        && cr.requestId != null
                        && cr.notifies.size() == 2
                        && cr.notifies.stream().allMatch(msg -> msg.contains("Req#" + cr.requestId));
                if (!ok) {
                    allMatched = false;
                }
                System.out.printf("  %s (%d->%d) | Req#%s | Notifies=%d | Targeted=%s%n",
                        cr.label, cr.fromFloor, cr.toFloor, cr.requestId, cr.notifies.size(), ok);
            }
            tc4TargetedNotify = allMatched;

            // Kiem tra STATUS hien thi du ca 2 thang o trang thai IDLE
            try (
                    Socket socket = new Socket(Config.HOST, Config.PORT);
                    BufferedReader in = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    PrintWriter out = new PrintWriter(
                            new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
            ) {
                socket.setSoTimeout(3000);
                in.readLine();
                in.readLine();
                out.println("STATUS");
                String statusLine = in.readLine();
                System.out.println("  STATUS -> " + statusLine);
                tc5StatusShowsTwo = statusLine != null
                        && statusLine.contains("Elevator#1")
                        && statusLine.contains("Elevator#2");
                out.println("QUIT");
                in.readLine();
            }

            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            long[] deadlocked = bean.findDeadlockedThreads();
            boolean noDeadlock = (deadlocked == null || deadlocked.length == 0);

            server.stop();
            serverThread.join(3000);

            List<String> tripCsv = server.getStatsService().readTripStatsCsv();
            boolean hasE1Csv = tripCsv.stream().skip(1).anyMatch(line -> line.endsWith(",1"));
            boolean hasE2Csv = tripCsv.stream().skip(1).anyMatch(line -> line.endsWith(",2"));
            tc6NoDeadlockAndCsv = noDeadlock && tripCsv.size() == 7 && hasE1Csv && hasE2Csv;
        } finally {
            server.stop();
            serverThread.join(3000);
        }

        System.out.println("\n================ KET QUA KIEM THU BUOC 6 ================");
        print("TC1 - Logic DispatchPolicy (SmartNearest & LeastLoaded)", tc1PolicyLogic);
        print("TC2 - 6 Client dong thoi phuc vu du 6/6 chuyen", tc2AllServed);
        print("TC3 - Phan viec ca 2 thang (Elevator#1 & Elevator#2 deu chay)", tc3BothElevatorsWorked);
        print("TC4 - Thong bao dung tung Client (khong gui nham giua 2 thang)", tc4TargetedNotify);
        print("TC5 - Lenh STATUS hien thi day du ca 2 thang", tc5StatusShowsTwo);
        print("TC6 - Khong Deadlock & CSV ghi nhan ca elevator_id 1 va 2", tc6NoDeadlockAndCsv);
        System.out.println("=========================================================");

        if (tc1PolicyLogic && tc2AllServed && tc3BothElevatorsWorked
                && tc4TargetedNotify && tc5StatusShowsTwo && tc6NoDeadlockAndCsv) {
            System.out.println("=== BUOC 6 THANH CONG (6/6 PASS) ===");
        } else {
            System.out.println("=== BUOC 6 CO TEST CASE FAIL, CAN KIEM TRA LAI ===");
        }
    }

    private static void runClient(ClientResult cr, CountDownLatch readyLatch, CountDownLatch startLatch) {
        try (
                Socket socket = new Socket(Config.HOST, Config.PORT);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            socket.setSoTimeout(25000);
            in.readLine();
            in.readLine();

            readyLatch.countDown();
            startLatch.await(5, TimeUnit.SECONDS);

            out.println("CALL " + cr.fromFloor + " " + cr.toFloor);

            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("OK ")) {
                    Matcher m = REQ_ID_PATTERN.matcher(line);
                    if (m.find()) {
                        cr.requestId = m.group(1);
                    }
                } else if (line.startsWith("[NOTIFY]")) {
                    cr.notifies.add(line);
                    if (cr.notifies.size() >= 2) {
                        break;
                    }
                }
            }

            out.println("QUIT");
            in.readLine();
        } catch (Exception e) {
            cr.error = e.getMessage();
        }
    }

    private static void print(String name, boolean pass) {
        System.out.printf("  [%s] %s%n", pass ? "PASS" : "FAIL", name);
    }
}