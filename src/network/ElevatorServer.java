package network;

import analytics.StatsService;
import config.Config;
import core.DispatchPolicy;
import core.ElevatorController;
import core.ElevatorWorker;
import exception.InvalidFloorException;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

public class ElevatorServer implements ElevatorController.EventListener {

    private final int port;
    private final List<ElevatorController> controllers;
    private final DispatchPolicy dispatchPolicy;
    private final StatsService statsService;
    private final ExecutorService clientPool;
    private final AtomicInteger clientSequence;
    private final AtomicLong requestIdGenerator;
    private final Set<ClientHandler> activeClients;
    private final ConcurrentHashMap<Long, ClientHandler> requestOwners;

    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private final List<Thread> workerThreads;

    public ElevatorServer(int port) {
        this(port, Config.ELEVATOR_COUNT, DispatchPolicy.smartNearest(), new StatsService());
    }

    public ElevatorServer(int port, StatsService statsService) {
        this(port, Config.ELEVATOR_COUNT, DispatchPolicy.smartNearest(), statsService);
    }

    public ElevatorServer(int port, int elevatorCount, DispatchPolicy dispatchPolicy, StatsService statsService) {
        int safeCount = Math.max(1, elevatorCount);
        this.port = port;
        this.dispatchPolicy = dispatchPolicy != null ? dispatchPolicy : DispatchPolicy.smartNearest();
        this.statsService = statsService != null ? statsService : new StatsService();
        this.clientPool = Executors.newFixedThreadPool(Config.MAX_CLIENT_THREADS);
        this.clientSequence = new AtomicInteger(1);
        this.requestIdGenerator = new AtomicLong(1L);
        this.activeClients = ConcurrentHashMap.newKeySet();
        this.requestOwners = new ConcurrentHashMap<>();
        this.workerThreads = new ArrayList<>();
        this.running = false;

        List<ElevatorController> list = new ArrayList<>();
        for (int id = 1; id <= safeCount; id++) {
            ElevatorController controller = new ElevatorController(id, requestIdGenerator);
            controller.addEventListener(this);
            list.add(controller);
        }
        this.controllers = Collections.unmodifiableList(list);
    }

    public StatsService getStatsService() {
        return statsService;
    }

    public int getElevatorCount() {
        return controllers.size();
    }

    public void start() {
        running = true;

        // Khoi dong luong dieu khien cho tung thang may
        workerThreads.clear();
        for (ElevatorController controller : controllers) {
            Thread worker = new Thread(
                    new ElevatorWorker(controller),
                    "Elevator-Worker-" + controller.getElevatorId()
            );
            workerThreads.add(worker);
            worker.start();
        }

        // Dang ky hook de Ctrl+C tat Server sach se va xuat bao cao CSV
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "Server-Shutdown-Hook"));

        // Mo ServerSocket bang try-with-resources
        try (ServerSocket server = new ServerSocket(port)) {
            this.serverSocket = server;
            System.out.println("=== ELEVATOR TCP SERVER DANG CHAY ===");
            System.out.println("Lang nghe tai " + Config.HOST + ":" + port
                    + " | So tang: " + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR
                    + " | So thang: " + controllers.size()
                    + " | Chien luoc: " + dispatchPolicy.name()
                    + " | Max client threads: " + Config.MAX_CLIENT_THREADS);
            System.out.println("CSV StateLog : " + statsService.getStateLogPath().toAbsolutePath());
            System.out.println("CSV TripStats: " + statsService.getTripStatsPath().toAbsolutePath());
            System.out.println("Nhan Ctrl+C de dung Server an toan.");

            while (running) {
                try {
                    Socket clientSocket = server.accept();
                    String clientName = "Client-" + clientSequence.getAndIncrement();
                    ClientHandler handler = new ClientHandler(clientSocket, clientName, this);
                    activeClients.add(handler);
                    clientPool.submit(handler);
                    System.out.println("[CONNECT] " + clientName + " ket noi tu " + clientSocket.getRemoteSocketAddress());
                } catch (SocketException e) {
                    if (!running) {
                        break;
                    }
                    System.err.println("[SERVER ERROR] Loi accept socket: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("[SERVER ERROR] Khong the mo cong " + port + ": " + e.getMessage());
        } finally {
            stop();
        }
    }

    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        System.out.println("[SHUTDOWN] Dang dung ElevatorServer...");

        // 1. Dong ServerSocket de thoat vong lap accept()
        ServerSocket currentServerSocket = this.serverSocket;
        if (currentServerSocket != null && !currentServerSocket.isClosed()) {
            try {
                currentServerSocket.close();
            } catch (IOException ignored) {
            }
        }

        // 2. Dong tat ca ket noi Client dang mo
        for (ClientHandler handler : activeClients) {
            handler.sendMessage("[SERVER] Server dang tat. Ket noi se dong.");
            handler.closeQuietly();
        }
        activeClients.clear();
        requestOwners.clear();

        // 3. Dung tat ca luong thang may sach se bang shutdown() + notifyAll()
        for (ElevatorController controller : controllers) {
            controller.shutdown();
        }
        for (Thread worker : workerThreads) {
            try {
                worker.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // 4. Tat ExecutorService an toan
        clientPool.shutdown();
        try {
            if (!clientPool.awaitTermination(3, TimeUnit.SECONDS)) {
                clientPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            clientPool.shutdownNow();
            Thread.currentThread().interrupt();
        }

        // 5. Dong bo xuat CSV va in bao cao thong ke Streams
        statsService.exportAllToCsv();
        System.out.println(statsService.formatDetailedReport());
        System.out.println("[SHUTDOWN] ElevatorServer da dung an toan.");
    }

    // Chọn thang bằng DispatchPolicy, đăng ký yêu cầu và gắn chủ sở hữu requestId an toàn.
    // [synchronized] Khóa trên chính `chosen` để đảm bảo `requestOwners.put(...)` hoàn tất
    // trước khi `ElevatorWorker` của thang đó kịp đón khách và tra cứu `requestOwners` để gửi [NOTIFY].
    public PassengerRequest submitRequestForClient(ClientHandler handler, int fromFloor, int toFloor)
            throws InvalidFloorException {
        ElevatorController.validateFloors(fromFloor, toFloor);

        ElevatorController chosen = dispatchPolicy.selectElevator(controllers, fromFloor, toFloor);
        synchronized (chosen) {
            PassengerRequest request = chosen.submitRequest(handler.getClientName(), fromFloor, toFloor);
            requestOwners.put(request.requestId(), handler);
            System.out.printf("[DISPATCH] Req#%d (%s: %d->%d) -> giao cho Elevator#%d (%s)%n",
                    request.requestId(), handler.getClientName(), fromFloor, toFloor,
                    chosen.getElevatorId(), dispatchPolicy.name());
            return request;
        }
    }

    public String getStatusSummary() {
        // [Java Streams] Duyệt danh sách các thang máy, ánh xạ sang chuỗi trạng thái rồi ghép bằng " || "
        String elevatorsStatus = controllers.stream()
                .map(ElevatorController::getStatusSummary)
                .collect(Collectors.joining(" || "));
        return elevatorsStatus + " | ActiveClients=" + activeClients.size();
    }

    public String getStatsSummary() {
        return statsService.getCompactSummary();
    }

    public void removeClient(ClientHandler handler) {
        activeClients.remove(handler);
        requestOwners.entrySet().removeIf(entry -> entry.getValue() == handler);
        System.out.println("[DISCONNECT] " + handler.getClientName() + " da ngat ket noi.");
    }

    // ================== XU LY SU KIEN TU ELEVATOR CONTROLLER ==================

    @Override
    public void onStateChanged(StateLog log) {
        statsService.recordStateLog(log);
        System.out.printf("[STATE] Elevator#%d | Tang %2d | %-11s | Huong %-4s | Pending=%d%n",
                log.elevatorId(), log.floor(), log.state(), log.direction(), log.pendingCount());
    }

    @Override
    public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
        System.out.printf("  >>> DON KHACH | Elevator#%d | Req#%d (%s) tai tang %d -> tang %d | wait=%dms%n",
                elevatorId, request.requestId(), request.clientName(),
                request.fromFloor(), request.toFloor(), waitTimeMs);

        ClientHandler owner = requestOwners.get(request.requestId());
        if (owner != null) {
            owner.sendMessage(String.format(
                    "[NOTIFY] Thang #%d da DEN tang %d don ban! (Req#%d -> tang %d, thoi gian cho: %d ms)",
                    elevatorId, request.fromFloor(), request.requestId(), request.toFloor(), waitTimeMs
            ));
        }
    }

    @Override
    public void onPassengerDroppedOff(int elevatorId, TripStat tripStat) {
        statsService.recordTripStat(tripStat);

        System.out.printf("  <<< TRA KHACH | Elevator#%d | Req#%d (%s) tai tang %d | wait=%dms | travel=%dms%n",
                elevatorId, tripStat.requestId(), tripStat.clientName(), tripStat.toFloor(),
                tripStat.waitTimeMs(), tripStat.travelTimeMs());

        ClientHandler owner = requestOwners.remove(tripStat.requestId());
        if (owner != null) {
            owner.sendMessage(String.format(
                    "[NOTIFY] Thang #%d da DEN tang dich %d! (Req#%d, cho: %d ms, di chuyen: %d ms)",
                    elevatorId, tripStat.toFloor(), tripStat.requestId(),
                    tripStat.waitTimeMs(), tripStat.travelTimeMs()
            ));
        }
    }

    public static void main(String[] args) {
        int port = Config.PORT;
        int elevatorCount = Config.ELEVATOR_COUNT;
        DispatchPolicy policy = DispatchPolicy.smartNearest();

        if (args.length >= 1) {
            try {
                int parsedPort = Integer.parseInt(args[0]);
                if (parsedPort >= 1 && parsedPort <= 65535) {
                    port = parsedPort;
                } else {
                    System.err.println("[WARN] Cong ngoai pham vi 1..65535, dung mac dinh: " + Config.PORT);
                }
            } catch (NumberFormatException e) {
                System.err.println("[WARN] Tham so port khong hop le '" + args[0] + "', dung mac dinh: " + Config.PORT);
            }
        }

        if (args.length >= 2) {
            try {
                int parsedCount = Integer.parseInt(args[1]);
                if (parsedCount >= 1) {
                    elevatorCount = parsedCount;
                } else {
                    System.err.println("[WARN] So thang phai >= 1, dung mac dinh: " + Config.ELEVATOR_COUNT);
                }
            } catch (NumberFormatException e) {
                System.err.println("[WARN] Tham so elevatorCount khong hop le '" + args[1] + "', dung mac dinh: " + Config.ELEVATOR_COUNT);
            }
        }

        if (args.length >= 3) {
            String policyArg = args[2].trim().toLowerCase();
            if ("smart".equals(policyArg)) {
                policy = DispatchPolicy.smartNearest();
            } else if ("least".equals(policyArg)) {
                policy = DispatchPolicy.leastLoaded();
            } else {
                System.err.println("[WARN] Tham so policy khong hop le '" + args[2] + "' (chi nhan: smart | least), dung mac dinh: smart");
            }
        }

        ElevatorServer server = new ElevatorServer(port, elevatorCount, policy, new StatsService());
        server.start();
    }
}