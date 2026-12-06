import config.Config;
import core.DispatchPolicy;
import core.ElevatorController;
import core.ElevatorWorker;
import exception.InvalidFloorException;
import model.Direction;
import model.ElevatorState;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public class DispatchAndLookEdgeTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=== KIEM THU CA BIEN: LOOK, DISPATCH POLICY & NGOAI LE ===");

        boolean tc1 = testFloorValidationEdges();
        boolean tc2 = testNearestSmartPolicyEdges();
        boolean tc3 = testLeastLoadedTieBreaking();
        boolean tc4 = testLookReversalWithoutGoingToTop();
        boolean tc5 = testOppositeDirectionSameFloor();
        boolean tc6 = testShutdownWakesIdleWorker();

        System.out.println("\n================ KET QUA KIEM THU CA BIEN ================");
        printResult("TC1 - Kiem tra bien tang & InvalidFloorException", tc1);
        printResult("TC2 - NearestSmartPolicy (IDLE, tai, huong di chuyen)", tc2);
        printResult("TC3 - LeastLoadedPolicy (it tai nhat & hoa khoang cach)", tc3);
        printResult("TC4 - LOOK dao chieu tai diem cuoi (khong chay len tang 10)", tc4);
        printResult("TC5 - Hai khach cung tang di nguoc chieu (UP & DOWN)", tc5);
        printResult("TC6 - shutdown() danh thuc luong dang ngu wait() sach se", tc6);
        System.out.println("==========================================================");

        if (tc1 && tc2 && tc3 && tc4 && tc5 && tc6) {
            System.out.println("=== TAT CA CA BIEN DEU DAT (6/6 PASS) ===");
        } else {
            System.out.println("=== CO CA BIEN FAIL, CAN KIEM TRA LAI ===");
            System.exit(1);
        }
    }

    private static boolean testFloorValidationEdges() {
        int[][] invalidPairs = {
                {0, 5},
                {1, 11},
                {-2, 3},
                {5, 5},
                {Config.MIN_FLOOR - 1, Config.MAX_FLOOR + 1}
        };
        for (int[] pair : invalidPairs) {
            try {
                ElevatorController.validateFloors(pair[0], pair[1]);
                return false;
            } catch (InvalidFloorException expected) {
                // Hop le: da nem dung ngoai le
            }
        }
        try {
            ElevatorController.validateFloors(Config.MIN_FLOOR, Config.MAX_FLOOR);
            ElevatorController.validateFloors(Config.MAX_FLOOR, Config.MIN_FLOOR);
            return true;
        } catch (InvalidFloorException unexpected) {
            return false;
        }
    }

    private static boolean testNearestSmartPolicyEdges() throws Exception {
        AtomicLong gen = new AtomicLong(1L);
        ElevatorController e1 = new ElevatorController(1, gen);
        ElevatorController e2 = new ElevatorController(2, gen);

        // E1 dang co 2 yeu cau cho, E2 dang IDLE tai tang 1
        e1.submitRequest("A", 2, 8);
        e1.submitRequest("B", 3, 9);

        DispatchPolicy smart = DispatchPolicy.smartNearest();
        ElevatorController picked = smart.selectElevator(List.of(e1, e2), 4, 7);
        return picked.getElevatorId() == 2;
    }

    private static boolean testLeastLoadedTieBreaking() throws Exception {
        AtomicLong gen = new AtomicLong(1L);
        ElevatorController e1 = new ElevatorController(1, gen);
        ElevatorController e2 = new ElevatorController(2, gen);

        // Di chuyen E2 len tang 5 (tai = 0), E1 o tang 1 (tai = 0)
        e2.completeFloorStep(ElevatorController.Action.MOVE_UP);
        e2.completeFloorStep(ElevatorController.Action.MOVE_UP);
        e2.completeFloorStep(ElevatorController.Action.MOVE_UP);
        e2.completeFloorStep(ElevatorController.Action.MOVE_UP); // E2 dang o tang 5

        DispatchPolicy least = DispatchPolicy.leastLoaded();
        // Goi tai tang 6 -> tai bang nhau (0 == 0), chon E2 vi gan hon (|5-6| < |1-6|)
        ElevatorController pickNear6 = least.selectElevator(List.of(e1, e2), 6, 9);
        // Goi tai tang 2 -> chon E1 vi gan hon (|1-2| < |5-2|)
        ElevatorController pickNear2 = least.selectElevator(List.of(e1, e2), 2, 8);

        return pickNear6.getElevatorId() == 2 && pickNear2.getElevatorId() == 1;
    }

    private static boolean testLookReversalWithoutGoingToTop() throws Exception {
        ElevatorController controller = new ElevatorController(1);
        List<Integer> visitedFloors = Collections.synchronizedList(new ArrayList<>());
        List<TripStat> completed = Collections.synchronizedList(new ArrayList<>());

        controller.addEventListener(new ElevatorController.EventListener() {
            @Override
            public void onStateChanged(StateLog log) {
                visitedFloors.add(log.floor());
            }

            @Override
            public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
            }

            @Override
            public void onPassengerDroppedOff(int elevatorId, TripStat tripStat) {
                completed.add(tripStat);
            }
        });

        Thread worker = new Thread(new ElevatorWorker(controller), "Edge-LOOK-Worker");
        worker.start();

        // Diem cao nhat la tang 4, sau do di xuong tang 2 -> LOOK khong duoc chay qua tang 4
        controller.submitRequest("UpUser", 1, 4);
        controller.submitRequest("DownUser", 4, 2);

        long deadline = System.currentTimeMillis() + 15000;
        while ((completed.size() < 2 || controller.hasPendingWork()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        controller.shutdown();
        worker.join(2000);

        int maxFloorReached = visitedFloors.stream().mapToInt(Integer::intValue).max().orElse(0);
        return completed.size() == 2 && maxFloorReached == 4;
    }

    private static boolean testOppositeDirectionSameFloor() throws Exception {
        ElevatorController controller = new ElevatorController(1);
        List<TripStat> completed = Collections.synchronizedList(new ArrayList<>());

        controller.addEventListener(new ElevatorController.EventListener() {
            @Override
            public void onStateChanged(StateLog log) {
            }

            @Override
            public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
            }

            @Override
            public void onPassengerDroppedOff(int elevatorId, TripStat tripStat) {
                completed.add(tripStat);
            }
        });

        Thread worker = new Thread(new ElevatorWorker(controller), "Edge-SameFloor-Worker");
        worker.start();

        // Hai khach cung goi tai tang 3 nhung di 2 huong nguoc nhau (3->5 va 3->1)
        controller.submitRequest("GoUp", 3, 5);
        controller.submitRequest("GoDown", 3, 1);

        long deadline = System.currentTimeMillis() + 18000;
        while ((completed.size() < 2 || controller.hasPendingWork()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        controller.shutdown();
        worker.join(2000);

        return completed.size() == 2 && controller.getState() == ElevatorState.IDLE
                && controller.getDirection() == Direction.NONE;
    }

    private static boolean testShutdownWakesIdleWorker() throws Exception {
        ElevatorController controller = new ElevatorController(1);
        Thread worker = new Thread(new ElevatorWorker(controller), "Edge-IdleShutdown-Worker");
        worker.start();

        // Cho luong vao wait() trong trang thai IDLE
        Thread.sleep(250);
        controller.shutdown();
        worker.join(1500);
        return !worker.isAlive();
    }

    private static void printResult(String label, boolean pass) {
        System.out.printf("  [%s] %s%n", pass ? "PASS" : "FAIL", label);
    }
}
