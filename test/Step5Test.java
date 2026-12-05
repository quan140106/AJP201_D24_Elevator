import config.Config;
import network.ElevatorServer;

import java.io.BufferedReader;
import java.io.IOException;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Step5Test {

    private static final Pattern REQ_ID_PATTERN = Pattern.compile("Req#(\\d+)");

    private static final class ClientOutcome {
        final String label;
        final int fromFloor;
        final int toFloor;
        String requestId;
        final List<String> notifications = Collections.synchronizedList(new ArrayList<>());
        boolean okReceived = false;
        boolean targetedOnly = false;
        String error;

        ClientOutcome(String label, int fromFloor, int toFloor) {
            this.label = label;
            this.fromFloor = fromFloor;
            this.toFloor = toFloor;
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== KIEM THU TONG THE BUOC 5 (END-TO-END TCP) ===");

        ElevatorServer server = new ElevatorServer(Config.PORT);
        Thread serverThread = new Thread(server::start, "Test5-ElevatorServer");
        serverThread.start();

        // Cho Server mo cong lang nghe xong
        Thread.sleep(500);

        boolean tc1InvalidFloor = false;
        boolean tc2InvalidProtocol = false;
        boolean tc3ConcurrentNoLoss = false;
        boolean tc4TargetedNotify = false;
        boolean tc5AbruptDisconnect = false;
        boolean tc6StatusAndStats = false;
        boolean tc7NoDeadlockAndCsv = false;

        try {
            // -----------------------------------------------------------------
            // TC1 & TC2: Kiem tra loi tang (InvalidFloorException) & sai cu phap (ProtocolException)
            // -----------------------------------------------------------------
            System.out.println("\n--- [TC1 & TC2] Kiem tra bat loi tang va loi giao thuc ---");
            try (
                    Socket socket = new Socket(Config.HOST, Config.PORT);
                    BufferedReader in = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    PrintWriter out = new PrintWriter(
                            new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
            ) {
                socket.setSoTimeout(3000);
                // Doc 2 dong WELCOME
                in.readLine();
                in.readLine();

                out.println("CALL 0 5");
                String r1 = in.readLine();
                out.println("CALL 3 99");
                String r2 = in.readLine();
                out.println("CALL 4 4");
                String r3 = in.readLine();

                tc1InvalidFloor = isError(r1) && isError(r2) && isError(r3);
                System.out.println("  CALL 0 5  -> " + r1);
                System.out.println("  CALL 3 99 -> " + r2);
                System.out.println("  CALL 4 4  -> " + r3);

                out.println("HELLO");
                String p1 = in.readLine();
                out.println("CALL 2");
                String p2 = in.readLine();
                out.println("CALL a b");
                String p3 = in.readLine();

                tc2InvalidProtocol = isError(p1) && isError(p2) && isError(p3);
                System.out.println("  HELLO     -> " + p1);
                System.out.println("  CALL 2    -> " + p2);
                System.out.println("  CALL a b  -> " + p3);

                out.println("QUIT");
                in.readLine();
            }

            // -----------------------------------------------------------------
            // TC3, TC4, TC5: 5 Client ket noi va gui CALL dong thoi
            // - 4 Client doi nhan du thong bao don & tra (kiem tra dung nguoi nhan)
            // - 1 Client (Client-Drop) ngat ket noi dot ngot ngay sau khi nhan OK
            // -----------------------------------------------------------------
            System.out.println("\n--- [TC3, TC4, TC5] 5 Client gui yeu cau dong thoi + 1 Client rot mang ---");
            CountDownLatch readyLatch = new CountDownLatch(5);
            CountDownLatch startLatch = new CountDownLatch(1);

            List<ClientOutcome> stayingOutcomes = List.of(
                    new ClientOutcome("Stay-1", 1, 4),
                    new ClientOutcome("Stay-2", 2, 6),
                    new ClientOutcome("Stay-3", 2, 5), // Chung tang goi 2 voi Stay-2
                    new ClientOutcome("Stay-4", 6, 3)  // Nguoc huong de test dao chieu LOOK
            );

            List<Thread> clientThreads = new ArrayList<>();
            for (ClientOutcome outcome : stayingOutcomes) {
                Thread t = new Thread(() -> runStayingClient(outcome, readyLatch, startLatch), outcome.label);
                clientThreads.add(t);
                t.start();
            }

            AtomicBoolean abruptClientSentOk = new AtomicBoolean(false);
            Thread abruptThread = new Thread(() -> {
                try (
                        Socket socket = new Socket(Config.HOST, Config.PORT);
                        BufferedReader in = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                        PrintWriter out = new PrintWriter(
                                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
                ) {
                    socket.setSoTimeout(5000);
                    in.readLine();
                    in.readLine();
                    readyLatch.countDown();
                    startLatch.await(5, TimeUnit.SECONDS);

                    out.println("CALL 4 1");
                    String okResp = in.readLine();
                    if (okResp != null && okResp.startsWith("OK ")) {
                        abruptClientSentOk.set(true);
                    }
                    // Dong cung socket ngay lap tuc khong gui QUIT (gia lap rot mang dot ngot)
                } catch (Exception e) {
                    System.err.println("[ABRUPT CLIENT ERROR] " + e.getMessage());
                }
            }, "Abrupt-Disconnect-Client");
            clientThreads.add(abruptThread);
            abruptThread.start();

            // Cho ca 5 Client san sang roi tha dong loat
            readyLatch.await(5, TimeUnit.SECONDS);
            startLatch.countDown();

            // Kiem tra deadlock giua chung khi he thong dang xu ly dong thoi
            Thread.sleep(2000);
            boolean midNoDeadlock = checkNoDeadlock();

            // Cho toan bo Client ket thuc
            for (Thread t : clientThreads) {
                t.join(25000);
            }

            // Cho Server hoan tat not chuyen cua Client da rot mang va quay ve IDLE
            long deadline = System.currentTimeMillis() + 20000;
            while (server.getStatsService().getTripStatsSnapshot().size() < 5
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(200);
            }
            Thread.sleep(500);

            int totalCompleted = server.getStatsService().getTripStatsSnapshot().size();
            tc3ConcurrentNoLoss = (totalCompleted == 5);
            tc5AbruptDisconnect = abruptClientSentOk.get() && (totalCompleted == 5);

            boolean allTargetedOk = true;
            for (ClientOutcome o : stayingOutcomes) {
                boolean hasReq = o.requestId != null;
                boolean exactTwoNotifies = o.notifications.size() == 2;
                boolean allMatchOwnReq = exactTwoNotifies
                        && o.notifications.stream().allMatch(msg -> msg.contains("Req#" + o.requestId));
                o.targetedOnly = o.okReceived && hasReq && allMatchOwnReq && o.error == null;
                if (!o.targetedOnly) {
                    allTargetedOk = false;
                }
                System.out.printf("  %s (%d->%d) | Req#%s | Notifies=%d | TargetedOnly=%s%n",
                        o.label, o.fromFloor, o.toFloor, o.requestId, o.notifications.size(), o.targetedOnly);
            }
            tc4TargetedNotify = allTargetedOk;

            // -----------------------------------------------------------------
            // TC6: Kiem tra lenh STATUS va STATS qua TCP sau khi hoan thanh 5 chuyen
            // -----------------------------------------------------------------
            System.out.println("\n--- [TC6] Kiem tra lenh STATUS va STATS qua TCP ---");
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
                String statusResp = in.readLine();
                out.println("STATS");
                String statsResp = in.readLine();

                System.out.println("  STATUS -> " + statusResp);
                System.out.println("  STATS  -> " + statsResp);

                boolean statusOk = statusResp != null
                        && statusResp.contains("State=IDLE")
                        && statusResp.contains("Waiting=0")
                        && statusResp.contains("Onboard=0");
                boolean statsOk = statsResp != null
                        && statsResp.contains("Trips=5")
                        && statsResp.contains("T2:2 chuyen");
                tc6StatusAndStats = statusOk && statsOk;

                out.println("QUIT");
                in.readLine();
            }

            // -----------------------------------------------------------------
            // TC7: Kiem tra khong deadlock va du lieu CSV sau khi tat Server
            // -----------------------------------------------------------------
            boolean endNoDeadlock = checkNoDeadlock();
            server.stop();
            serverThread.join(3000);

            List<String> stateCsv = server.getStatsService().readStateLogCsv();
            List<String> tripCsv = server.getStatsService().readTripStatsCsv();
            System.out.println("\n--- [TC7] Kiem tra Deadlock & Tep CSV ---");
            System.out.println("  Deadlock giua phien : " + (midNoDeadlock ? "KHONG" : "PHAT HIEN"));
            System.out.println("  Deadlock cuoi phien : " + (endNoDeadlock ? "KHONG" : "PHAT HIEN"));
            System.out.println("  data/state_log.csv  : " + stateCsv.size() + " dong");
            System.out.println("  data/trip_stats.csv : " + tripCsv.size() + " dong (ky vong 6 = 1 header + 5 chuyen)");

            tc7NoDeadlockAndCsv = midNoDeadlock && endNoDeadlock && stateCsv.size() > 10 && tripCsv.size() == 6;

        } finally {
            server.stop();
            serverThread.join(3000);
        }

        // In bang tong ket ket qua 7 test case
        System.out.println("\n================ KET QUA KIEM THU BUOC 5 ================");
        printResult("TC1 - Kiem tra loi tang (InvalidFloorException)", tc1InvalidFloor);
        printResult("TC2 - Kiem tra sai cu phap (ProtocolException)", tc2InvalidProtocol);
        printResult("TC3 - 5 Client dong thoi khong mat yeu cau", tc3ConcurrentNoLoss);
        printResult("TC4 - Thong bao dung tung Client (khong gui nham)", tc4TargetedNotify);
        printResult("TC5 - Client ngat ket noi dot ngot khong sap Server", tc5AbruptDisconnect);
        printResult("TC6 - Lenh STATUS (IDLE) va STATS (Trips=5, nhom T2)", tc6StatusAndStats);
        printResult("TC7 - Khong Deadlock & xuat/doc 2 tep CSV dung so dong", tc7NoDeadlockAndCsv);
        System.out.println("=========================================================");

        if (tc1InvalidFloor && tc2InvalidProtocol && tc3ConcurrentNoLoss
                && tc4TargetedNotify && tc5AbruptDisconnect && tc6StatusAndStats && tc7NoDeadlockAndCsv) {
            System.out.println("=== BUOC 5 THANH CONG (7/7 PASS) ===");
        } else {
            System.out.println("=== BUOC 5 CO TEST CASE FAIL, CAN KIEM TRA LAI ===");
        }
    }

    private static void runStayingClient(ClientOutcome outcome, CountDownLatch readyLatch, CountDownLatch startLatch) {
        try (
                Socket socket = new Socket(Config.HOST, Config.PORT);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)
        ) {
            socket.setSoTimeout(20000);
            in.readLine();
            in.readLine();

            readyLatch.countDown();
            startLatch.await(5, TimeUnit.SECONDS);

            out.println("CALL " + outcome.fromFloor + " " + outcome.toFloor);

            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("OK ")) {
                    outcome.okReceived = true;
                    Matcher m = REQ_ID_PATTERN.matcher(line);
                    if (m.find()) {
                        outcome.requestId = m.group(1);
                    }
                } else if (line.startsWith("[NOTIFY]")) {
                    outcome.notifications.add(line);
                    if (outcome.notifications.size() >= 2) {
                        break;
                    }
                }
            }

            out.println("QUIT");
            in.readLine();
        } catch (Exception e) {
            outcome.error = e.getMessage();
        }
    }

    private static boolean isError(String response) {
        return response != null && response.startsWith("ERROR ");
    }

    private static boolean checkNoDeadlock() {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        long[] deadlockedIds = bean.findDeadlockedThreads();
        return deadlockedIds == null || deadlockedIds.length == 0;
    }

    private static void printResult(String name, boolean pass) {
        System.out.printf("  [%s] %s%n", pass ? "PASS" : "FAIL", name);
    }
}