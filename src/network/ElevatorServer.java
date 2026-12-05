package network;

import config.Config;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class ElevatorServer implements ElevatorController.EventListener {

    private final int port;
    private final ElevatorController controller;
    private final ExecutorService clientPool;
    private final AtomicInteger clientSequence;
    private final Set<ClientHandler> activeClients;
    private final ConcurrentHashMap<Long, ClientHandler> requestOwners;

    // Bo dem co ban cho lenh STATS o Buoc 3 (Buoc 4 se thay bang StatsService)
    private final AtomicInteger completedTripsCount;
    private final AtomicLong totalWaitTimeMs;

    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private Thread workerThread;

    public ElevatorServer(int port) {
        this.port = port;
        this.controller = new ElevatorController(1);
        this.clientPool = Executors.newFixedThreadPool(Config.MAX_CLIENT_THREADS);
        this.clientSequence = new AtomicInteger(1);
        this.activeClients = ConcurrentHashMap.newKeySet();
        this.requestOwners = new ConcurrentHashMap<>();
        this.completedTripsCount = new AtomicInteger(0);
        this.totalWaitTimeMs = new AtomicLong(0);
        this.running = false;
        this.controller.addEventListener(this);
    }

    public void start() {
        running = true;

        // Khoi dong luong dieu khien thang may
        workerThread = new Thread(new ElevatorWorker(controller), "Elevator-Worker-1");
        workerThread.start();

        // Dang ky hook de Ctrl+C tat Server sach se
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "Server-Shutdown-Hook"));

        // Mo ServerSocket bang try-with-resources
        try (ServerSocket server = new ServerSocket(port)) {
            this.serverSocket = server;
            System.out.println("=== ELEVATOR TCP SERVER DANG CHAY ===");
            System.out.println("Lang nghe tai " + Config.HOST + ":" + port
                    + " | So tang: " + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR
                    + " | Max client threads: " + Config.MAX_CLIENT_THREADS);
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

        // 3. Dung luong thang may sach se bang shutdown() + notifyAll()
        controller.shutdown();
        if (workerThread != null) {
            try {
                workerThread.join(2000);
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

        System.out.println("[SHUTDOWN] ElevatorServer da dung an toan.");
    }

    // Dang ky yeu cau va gan chu so huu requestId trong cung monitor cua controller
    // De dam bao requestOwners luon duoc cap nhat TRUOC khi ElevatorWorker thuc day
    public PassengerRequest submitRequestForClient(ClientHandler handler, int fromFloor, int toFloor)
            throws InvalidFloorException {
        synchronized (controller) {
            PassengerRequest request = controller.submitRequest(handler.getClientName(), fromFloor, toFloor);
            requestOwners.put(request.requestId(), handler);
            return request;
        }
    }

    public String getStatusSummary() {
        return controller.getStatusSummary() + " | ActiveClients=" + activeClients.size();
    }

    public String getStatsSummary() {
        int count = completedTripsCount.get();
        if (count == 0) {
            return "Chua co chuyen di nao hoan thanh.";
        }
        double avgWait = (double) totalWaitTimeMs.get() / count;
        return String.format("Da hoan thanh: %d chuyen | Thoi gian cho TB: %.1f ms (chi tiet Streams/CSV se bo sung o Buoc 4)",
                count, avgWait);
    }

    public void removeClient(ClientHandler handler) {
        activeClients.remove(handler);
        requestOwners.entrySet().removeIf(entry -> entry.getValue() == handler);
        System.out.println("[DISCONNECT] " + handler.getClientName() + " da ngat ket noi.");
    }

    // ================== XU LY SU KIEN TU ELEVATOR CONTROLLER ==================

    @Override
    public void onStateChanged(StateLog log) {
        System.out.printf("[STATE] Elevator#%d | Tang %2d | %-11s | Huong %-4s | Pending=%d%n",
                log.elevatorId(), log.floor(), log.state(), log.direction(), log.pendingCount());
    }

    @Override
    public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
        System.out.printf("  >>> DON KHACH | Req#%d (%s) tai tang %d -> tang %d | wait=%dms%n",
                request.requestId(), request.clientName(), request.fromFloor(), request.toFloor(), waitTimeMs);

        // Chi gui thong bao cho DUNG Client da tao requestId nay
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
        completedTripsCount.incrementAndGet();
        totalWaitTimeMs.addAndGet(tripStat.waitTimeMs());

        System.out.printf("  <<< TRA KHACH | Req#%d (%s) tai tang %d | wait=%dms | travel=%dms%n",
                tripStat.requestId(), tripStat.clientName(), tripStat.toFloor(),
                tripStat.waitTimeMs(), tripStat.travelTimeMs());

        // Chi gui thong bao cho DUNG Client so huu requestId va xoa khoi map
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
        ElevatorServer server = new ElevatorServer(Config.PORT);
        server.start();
    }
}