import core.ElevatorController;
import core.ElevatorWorker;
import exception.InvalidFloorException;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Step2Test {

    public static void main(String[] args) throws Exception {
        System.out.println("=== KIEM THU BUOC 2: LOI MO PHONG THANG MAY (LOOK) ===");

        ElevatorController controller = new ElevatorController(1);
        List<TripStat> completedTrips = Collections.synchronizedList(new ArrayList<>());

        controller.addEventListener(new ElevatorController.EventListener() {
            @Override
            public void onStateChanged(StateLog log) {
                System.out.printf("[STATE] Elevator#%d | Tang %2d | %-11s | Huong %-4s | Pending=%d%n",
                        log.elevatorId(), log.floor(), log.state(), log.direction(), log.pendingCount());
            }

            @Override
            public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
                System.out.printf("  >>> DON KHACH  | Req#%d (%s) tai tang %d -> di tang %d | wait=%dms%n",
                        request.requestId(), request.clientName(), request.fromFloor(), request.toFloor(), waitTimeMs);
            }

            @Override
            public void onPassengerDroppedOff(int elevatorId, TripStat tripStat) {
                completedTrips.add(tripStat);
                System.out.printf("  <<< TRA KHACH  | Req#%d (%s) tai tang %d | wait=%dms | travel=%dms%n",
                        tripStat.requestId(), tripStat.clientName(), tripStat.toFloor(),
                        tripStat.waitTimeMs(), tripStat.travelTimeMs());
            }
        });

        Thread workerThread = new Thread(new ElevatorWorker(controller), "Elevator-1");
        workerThread.start();

        // Kiem tra ngoai le tang khong hop le
        try {
            controller.submitRequest("BadClient", 3, 3);
        } catch (InvalidFloorException e) {
            System.out.println("[CHECK ERROR] Bat dung loi tang: " + e.getMessage());
        }

        // Cho 300ms de thang vao IDLE va ngu bang wait()
        Thread.sleep(300);

        // Tinh huong 7 + 8: 3 luong dong thoi goi thang khi thang dang IDLE o tang 1
        // - Client-1: 1 -> 5 (goi ngay tai tang dang dung)
        // - Client-2: 3 -> 8 (phia tren cung huong len)
        // - Client-3: 3 -> 7 (cung tang 3 voi Client-2 -> nhieu khach goi cung 1 tang)
        Thread t1 = new Thread(() -> safeSubmit(controller, "Client-1", 1, 5));
        Thread t2 = new Thread(() -> safeSubmit(controller, "Client-2", 3, 8));
        Thread t3 = new Thread(() -> safeSubmit(controller, "Client-3", 3, 7));
        t1.start();
        t2.start();
        t3.start();
        t1.join();
        t2.join();
        t3.join();

        // Tinh huong 3: Khi thang dang di len, Client-4 o tang 6 goi di xuong (6 -> 2)
        Thread.sleep(1500);
        safeSubmit(controller, "Client-4", 6, 2);

        // Tinh huong 2: Khi thang chuan bi di xuong, Client-5 o tang 4 goi di xuong (4 -> 1)
        Thread.sleep(2500);
        safeSubmit(controller, "Client-5", 4, 1);

        // Cho den khi phuc vu xong ca 5 chuyen di va thang quay ve IDLE
        long deadline = System.currentTimeMillis() + 30000;
        while ((completedTrips.size() < 5 || controller.hasPendingWork())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
        }

        // Cho them 400ms de quan sat trang thai IDLE cuoi cung
        Thread.sleep(400);
        System.out.println("Trang thai cuoi: " + controller.getStatusSummary());
        System.out.println("Tong so chuyen da hoan thanh: " + completedTrips.size() + "/5");

        // Tat thang sach se bang shutdown() + notifyAll()
        controller.shutdown();
        workerThread.join(2000);

        if (completedTrips.size() == 5) {
            System.out.println("=== BUOC 2 THANH CONG ===");
        } else {
            System.out.println("=== BUOC 2 CHUA DU 5 CHUYEN, CAN KIEM TRA LAI ===");
        }
    }

    private static void safeSubmit(ElevatorController controller, String client, int from, int to) {
        try {
            PassengerRequest req = controller.submitRequest(client, from, to);
            System.out.printf("[SUBMIT] Req#%d | %s: %d -> %d (%s)%n",
                    req.requestId(), req.clientName(), req.fromFloor(), req.toFloor(), req.direction());
        } catch (InvalidFloorException e) {
            System.out.println("[ERROR] " + e.getMessage());
        }
    }
}