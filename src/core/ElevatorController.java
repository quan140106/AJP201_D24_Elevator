package core;

import config.Config;
import exception.InvalidFloorException;
import model.Direction;
import model.ElevatorState;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

public class ElevatorController {

    public enum Action {
        STOP_HERE,
        MOVE_UP,
        MOVE_DOWN,
        IDLE,
        SHUTDOWN
    }

    // Anh chup trang thai nhat quan cua 1 thang de DispatchPolicy danh gia ma khong gay deadlock
    public record Snapshot(
            int elevatorId,
            int currentFloor,
            ElevatorState state,
            Direction direction,
            int pendingLoad
    ) {
    }

    public interface EventListener {
        void onStateChanged(StateLog log);

        void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs);

        void onPassengerDroppedOff(int elevatorId, TripStat tripStat);
    }

    private static final class ActivePassenger {
        private final PassengerRequest request;
        private final Instant pickedUpAt;
        private final long waitTimeMs;

        private ActivePassenger(PassengerRequest request, Instant pickedUpAt, long waitTimeMs) {
            this.request = request;
            this.pickedUpAt = pickedUpAt;
            this.waitTimeMs = waitTimeMs;
        }
    }

    private final int elevatorId;
    private final AtomicLong requestIdGenerator;
    private int currentFloor;
    private ElevatorState state;
    private Direction direction;
    private boolean running;

    // [TreeSet] Quản lý tập các tầng cần dừng theo chiều lên (upStops) và chiều xuống (downStops):
    // - Tự động sắp xếp tăng dần theo thứ tự tự nhiên (Comparable) và tự khử trùng lặp tầng.
    // - Hỗ trợ các thao tác tìm tầng lân cận của NavigableSet như higher(), lower(), ceiling(), floor()
    //   với độ phức tạp O(log n), rất phù hợp cho thuật toán điều phối LOOK.
    private final TreeSet<Integer> upStops;
    private final TreeSet<Integer> downStops;

    // Danh sach hanh khach dang cho theo tang goi (fromFloor)
    private final Map<Integer, List<PassengerRequest>> waitingPassengers;

    // Danh sach hanh khach dang trong thang theo tang den (toFloor)
    private final Map<Integer, List<ActivePassenger>> onboardPassengers;

    // Danh sach listener nhan su kien (dung cho log, thong bao Client, thong ke)
    private final List<EventListener> listeners;

    public ElevatorController() {
        this(1, new AtomicLong(1L));
    }

    public ElevatorController(int elevatorId) {
        this(elevatorId, new AtomicLong(1L));
    }

    public ElevatorController(int elevatorId, AtomicLong requestIdGenerator) {
        this.elevatorId = elevatorId;
        this.requestIdGenerator = requestIdGenerator != null ? requestIdGenerator : new AtomicLong(1L);
        this.currentFloor = Config.INITIAL_FLOOR;
        this.state = ElevatorState.IDLE;
        this.direction = Direction.NONE;
        this.running = true;
        this.upStops = new TreeSet<>();
        this.downStops = new TreeSet<>();
        this.waitingPassengers = new HashMap<>();
        this.onboardPassengers = new HashMap<>();
        this.listeners = new CopyOnWriteArrayList<>();
    }

    public static void validateFloors(int fromFloor, int toFloor) throws InvalidFloorException {
        if (!Config.isValidFloor(fromFloor)) {
            throw new InvalidFloorException(
                    "Tang goi khong hop le: " + fromFloor + " (cho phep " + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR + ")"
            );
        }
        if (!Config.isValidFloor(toFloor)) {
            throw new InvalidFloorException(
                    "Tang den khong hop le: " + toFloor + " (cho phep " + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR + ")"
            );
        }
        if (fromFloor == toFloor) {
            throw new InvalidFloorException("Tang goi va tang den phai khac nhau (" + fromFloor + ")");
        }
    }

    public void addEventListener(EventListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeEventListener(EventListener listener) {
        listeners.remove(listener);
    }

    public int getElevatorId() {
        return elevatorId;
    }

    public synchronized Snapshot getSnapshot() {
        // Công thức tổng tải hiện tại: pendingLoad = countWaitingLocked() + countOnboardLocked()
        // - countWaitingLocked(): tổng số khách đang chờ đón tại các tầng (waitingPassengers)
        // - countOnboardLocked(): tổng số khách đang ở trong cabin thang máy (onboardPassengers)
        return new Snapshot(
                elevatorId,
                currentFloor,
                state,
                direction,
                countWaitingLocked() + countOnboardLocked()
        );
    }

    /**
     * [synchronized + notifyAll] Nhận yêu cầu gọi thang từ nhiều luồng ClientHandler đồng thời.
     * - Từ khóa `synchronized` khóa trên monitor của chính đối tượng ElevatorController (`this`),
     *   đảm bảo tính nguyên tử và tránh race condition khi nhiều Client cùng ghi vào
     *   `waitingPassengers`, `upStops`, `downStops` trong lúc `ElevatorWorker` đang đọc/cập nhật.
     * - Sau khi thêm tầng vào TreeSet tương ứng, gọi `notifyAll()` để đánh thức luồng
     *   `ElevatorWorker` nếu nó đang tạm dừng (ngủ) trong `waitForWork()` ở trạng thái IDLE.
     */
    public synchronized PassengerRequest submitRequest(String clientName, int fromFloor, int toFloor)
            throws InvalidFloorException {
        validateFloors(fromFloor, toFloor);

        String safeClient = (clientName == null || clientName.isBlank()) ? "Anonymous" : clientName.trim();
        PassengerRequest request = new PassengerRequest(
                requestIdGenerator.getAndIncrement(),
                safeClient,
                fromFloor,
                toFloor,
                Instant.now()
        );

        waitingPassengers.computeIfAbsent(fromFloor, k -> new ArrayList<>()).add(request);

        // [TreeSet] Thêm tầng gọi vào tập dừng tương ứng; nếu nhiều khách cùng gọi tại 1 tầng,
        // TreeSet tự động loại bỏ phần tử trùng và duy trì thứ tự tăng dần trong O(log n).
        if (request.direction() == Direction.UP) {
            upStops.add(fromFloor);
        } else {
            downStops.add(fromFloor);
        }

        // [notifyAll] Đánh thức luồng ElevatorWorker đang chờ trong wait() (nếu thang đang IDLE)
        notifyAll();
        return request;
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized boolean hasPendingWork() {
        return !upStops.isEmpty()
                || !downStops.isEmpty()
                || !waitingPassengers.isEmpty()
                || !onboardPassengers.isEmpty();
    }

    /**
     * [synchronized] Chuyển thang sang trạng thái IDLE khi không còn việc và tạo StateLog.
     * - Chỉ khóa khối `synchronized (this)` để kiểm tra và cập nhật `state`/`direction` nhất quán.
     * - Gọi `notifyStateChanged(idleLog)` BÊN NGOÀI khối `synchronized` để tránh giữ khóa khi chạy
     *   I/O (ghi CSV, in log, gửi socket) và ngăn nguy cơ deadlock với các khóa khác ở tầng Server.
     */
    public boolean transitionToIdleIfNoWork() {
        StateLog idleLog = null;
        synchronized (this) {
            if (!running || hasPendingWork()) {
                return false;
            }
            if (state != ElevatorState.IDLE || direction != Direction.NONE) {
                state = ElevatorState.IDLE;
                direction = Direction.NONE;
                idleLog = createStateLogLocked();
            }
        }
        if (idleLog != null) {
            notifyStateChanged(idleLog);
        }
        return true;
    }

    /**
     * [synchronized + wait] Cho luồng ElevatorWorker ngủ khi chưa có yêu cầu nào để không tốn CPU (tránh busy-waiting).
     * - Khi gọi `wait()`, luồng hiện tại tự động NHẢ khóa monitor (`this`) và chuyển sang trạng thái WAITING,
     *   nhờ đó các luồng `ClientHandler` vẫn vào được `submitRequest()` để thêm yêu cầu mới và gọi `notifyAll()`.
     * - Bắt buộc dùng vòng lặp `while` (thay vì `if`) để kiểm tra lại điều kiện sau khi thức dậy,
     *   phòng tránh hiện tượng thức dậy giả (spurious wakeup) hoặc trường hợp Server gọi `shutdown()`.
     */
    public synchronized void waitForWork() throws InterruptedException {
        while (running && !hasPendingWork()) {
            wait();
        }
    }

    // Thuat toan LOOK: quyet dinh dung tai tang hien tai hay di chuyen 1 tang
    public Action decideNextAction() {
        StateLog moveLog = null;
        Action action;

        synchronized (this) {
            if (!running) {
                return Action.SHUTDOWN;
            }
            if (!hasPendingWork()) {
                return Action.IDLE;
            }

            // Tinh huong 7: Thang vua thuc day tu IDLE (chua co huong)
            if (direction == Direction.NONE) {
                if (hasOnboardDropoffLocked(currentFloor)) {
                    return Action.STOP_HERE;
                }
                if (upStops.contains(currentFloor)) {
                    direction = Direction.UP;
                    return Action.STOP_HERE;
                }
                if (downStops.contains(currentFloor)) {
                    direction = Direction.DOWN;
                    return Action.STOP_HERE;
                }
                int nearest = findNearestStopLocked(currentFloor);
                direction = nearest > currentFloor ? Direction.UP : Direction.DOWN;
            }

            // Kiem tra co phai dung tai tang hien tai khong
            if (shouldStopAtCurrentFloorLocked()) {
                return Action.STOP_HERE;
            }

            // Tinh huong 4: Khong con yeu cau phia truoc -> dao huong (LOOK)
            if (direction == Direction.UP && !hasStopAboveLocked(currentFloor)) {
                if (downStops.contains(currentFloor)) {
                    direction = Direction.DOWN;
                    return Action.STOP_HERE;
                }
                if (hasStopBelowLocked(currentFloor)) {
                    direction = Direction.DOWN;
                }
            } else if (direction == Direction.DOWN && !hasStopBelowLocked(currentFloor)) {
                if (upStops.contains(currentFloor)) {
                    direction = Direction.UP;
                    return Action.STOP_HERE;
                }
                if (hasStopAboveLocked(currentFloor)) {
                    direction = Direction.UP;
                }
            }

            // Di chuyen tung tang theo huong da chon
            if (direction == Direction.UP && currentFloor < Config.MAX_FLOOR) {
                state = ElevatorState.MOVING_UP;
                action = Action.MOVE_UP;
                moveLog = createStateLogLocked();
            } else if (direction == Direction.DOWN && currentFloor > Config.MIN_FLOOR) {
                state = ElevatorState.MOVING_DOWN;
                action = Action.MOVE_DOWN;
                moveLog = createStateLogLocked();
            } else {
                return Action.STOP_HERE;
            }
        }

        if (moveLog != null) {
            notifyStateChanged(moveLog);
        }
        return action;
    }

    // Cap nhat tang hien tai sau khi di chuyen xong 1 tang
    public synchronized void completeFloorStep(Action moveAction) {
        if (moveAction == Action.MOVE_UP && currentFloor < Config.MAX_FLOOR) {
            currentFloor++;
        } else if (moveAction == Action.MOVE_DOWN && currentFloor > Config.MIN_FLOOR) {
            currentFloor--;
        }
    }

    // Mo cua tai tang hien tai
    public void openDoorAtCurrentFloor() {
        StateLog openLog;
        synchronized (this) {
            state = ElevatorState.DOOR_OPEN;
            openLog = createStateLogLocked();
        }
        notifyStateChanged(openLog);
    }

    // Xu ly tra khach va don khach tai tang hien tai
    public void processStopAtCurrentFloor() {
        List<TripStat> droppedTrips = new ArrayList<>();
        List<PickedEvent> pickedEvents = new ArrayList<>();

        synchronized (this) {
            Instant now = Instant.now();

            // Buoc A: Tra toan bo hanh khach co tang den == currentFloor
            List<ActivePassenger> arriving = onboardPassengers.remove(currentFloor);
            if (arriving != null) {
                for (ActivePassenger active : arriving) {
                    PassengerRequest req = active.request;
                    // Công thức tính thời gian di chuyển (ms):
                    //   travelTimeMs = max(0, now - active.pickedUpAt)
                    // - active.pickedUpAt: mốc thời gian khách bước lên thang tại tầng gọi (fromFloor)
                    // - now              : mốc thời gian thang mở cửa trả khách tại tầng đích (toFloor)
                    // - Duration.between(...).toMillis(): hiệu thời gian đổi sang mili-giây
                    // - Math.max(0L, ...): chặn dưới bằng 0 để tránh giá trị âm nếu đồng hồ hệ thống bị lệch
                    long travelTimeMs = Math.max(0L, Duration.between(active.pickedUpAt, now).toMillis());
                    TripStat stat = new TripStat(
                            req.requestId(),
                            req.clientName(),
                            req.fromFloor(),
                            req.toFloor(),
                            active.waitTimeMs,
                            travelTimeMs,
                            elevatorId
                    );
                    droppedTrips.add(stat);
                }
            }

            // Buoc B: Kiem tra dao huong tai diem cuoi (LOOK) truoc khi don khach nguoc chieu
            if (direction == Direction.UP
                    && !hasWaitingInDirectionLocked(currentFloor, Direction.UP)
                    && !hasStopAboveLocked(currentFloor)) {
                if (hasWaitingInDirectionLocked(currentFloor, Direction.DOWN) || hasStopBelowLocked(currentFloor)) {
                    direction = Direction.DOWN;
                }
            } else if (direction == Direction.DOWN
                    && !hasWaitingInDirectionLocked(currentFloor, Direction.DOWN)
                    && !hasStopBelowLocked(currentFloor)) {
                if (hasWaitingInDirectionLocked(currentFloor, Direction.UP) || hasStopAboveLocked(currentFloor)) {
                    direction = Direction.UP;
                }
            } else if (direction == Direction.NONE) {
                if (hasWaitingInDirectionLocked(currentFloor, Direction.UP)) {
                    direction = Direction.UP;
                } else if (hasWaitingInDirectionLocked(currentFloor, Direction.DOWN)) {
                    direction = Direction.DOWN;
                }
            }

            // Buoc C: Don tat ca hanh khach o tang hien tai di cung huong voi thang
            List<PassengerRequest> waiters = waitingPassengers.get(currentFloor);
            if (waiters != null && !waiters.isEmpty()) {
                Iterator<PassengerRequest> iterator = waiters.iterator();
                while (iterator.hasNext()) {
                    PassengerRequest req = iterator.next();
                    if (req.direction() == direction) {
                        iterator.remove();
                        // Công thức tính thời gian chờ (ms):
                        //   waitTimeMs = max(0, now - req.createdAt())
                        // - req.createdAt(): mốc thời gian khách gửi yêu cầu gọi thang (lệnh CALL)
                        // - now            : mốc thời gian thang đến tầng gọi (fromFloor) và đón khách
                        // - Duration.between(...).toMillis(): hiệu thời gian đổi sang mili-giây
                        // - Math.max(0L, ...): chặn dưới bằng 0 để đảm bảo thời gian chờ không âm
                        long waitTimeMs = Math.max(0L, Duration.between(req.createdAt(), now).toMillis());
                        ActivePassenger active = new ActivePassenger(req, now, waitTimeMs);
                        onboardPassengers.computeIfAbsent(req.toFloor(), k -> new ArrayList<>()).add(active);

                        if (req.direction() == Direction.UP) {
                            upStops.add(req.toFloor());
                        } else {
                            downStops.add(req.toFloor());
                        }
                        pickedEvents.add(new PickedEvent(req, waitTimeMs));
                    }
                }
                if (waiters.isEmpty()) {
                    waitingPassengers.remove(currentFloor);
                }
            }

            // Don dep tang hien tai khoi TreeSet neu khong con yeu cau nao nua
            cleanupStopAtFloorLocked(currentFloor);
        }

        // Ban su kien ra ngoai khoa synchronized
        for (TripStat stat : droppedTrips) {
            for (EventListener listener : listeners) {
                listener.onPassengerDroppedOff(elevatorId, stat);
            }
        }
        for (PickedEvent picked : pickedEvents) {
            for (EventListener listener : listeners) {
                listener.onPassengerPickedUp(elevatorId, picked.request, picked.waitTimeMs);
            }
        }
    }

    /**
     * [synchronized + notifyAll] Dừng vòng lặp điều khiển thang máy an toàn.
     * Đặt `running = false` dưới khóa monitor rồi gọi `notifyAll()` để đánh thức ngay
     * `ElevatorWorker` nếu luồng này đang ngủ trong `waitForWork()`.
     */
    public synchronized void shutdown() {
        running = false;
        notifyAll();
    }

    public synchronized String getStatusSummary() {
        return String.format(
                "Elevator#%d | Floor=%d | State=%s | Direction=%s | UpStops=%s | DownStops=%s | Waiting=%d | Onboard=%d",
                elevatorId,
                currentFloor,
                state,
                direction,
                upStops,
                downStops,
                countWaitingLocked(),
                countOnboardLocked()
        );
    }

    public synchronized int getCurrentFloor() {
        return currentFloor;
    }

    public synchronized ElevatorState getState() {
        return state;
    }

    public synchronized Direction getDirection() {
        return direction;
    }

    // ================== CAC HAM HO TRO NOI BO (DA GIU KHOA) ==================

    private boolean shouldStopAtCurrentFloorLocked() {
        if (hasOnboardDropoffLocked(currentFloor)) {
            return true;
        }
        if (direction == Direction.UP) {
            if (upStops.contains(currentFloor)) {
                return true;
            }
            if (!hasStopAboveLocked(currentFloor) && downStops.contains(currentFloor)) {
                return true;
            }
        } else if (direction == Direction.DOWN) {
            if (downStops.contains(currentFloor)) {
                return true;
            }
            if (!hasStopBelowLocked(currentFloor) && upStops.contains(currentFloor)) {
                return true;
            }
        }
        return false;
    }

    // [TreeSet] Dùng higher(floor) (tìm phần tử nhỏ nhất > floor trong O(log n))
    // để kiểm tra nhanh phía trên còn tầng dừng nào không phục vụ đảo chiều LOOK.
    private boolean hasStopAboveLocked(int floor) {
        return upStops.higher(floor) != null || downStops.higher(floor) != null;
    }

    // [TreeSet] Dùng lower(floor) (tìm phần tử lớn nhất < floor trong O(log n))
    // để kiểm tra nhanh phía dưới còn tầng dừng nào không.
    private boolean hasStopBelowLocked(int floor) {
        return upStops.lower(floor) != null || downStops.lower(floor) != null;
    }

    // [TreeSet] Dùng ceiling(floor) (>= floor) và floor(floor) (<= floor) trên cả 2 TreeSet
    // để lấy tối đa 4 tầng ứng viên gần vị trí hiện tại nhất trong O(log n) mà không cần duyệt toàn bộ tập.
    private int findNearestStopLocked(int floor) {
        Integer best = null;
        int bestDist = Integer.MAX_VALUE;

        Integer[] candidates = new Integer[]{
                upStops.ceiling(floor),
                upStops.floor(floor),
                downStops.ceiling(floor),
                downStops.floor(floor)
        };

        for (Integer candidate : candidates) {
            if (candidate != null) {
                // Công thức khoảng cách tầng: dist = |candidate - floor|
                // - candidate: tầng dừng ứng viên gần nhất phía trên (ceiling) hoặc phía dưới (floor)
                // - floor    : tầng hiện tại của thang máy
                // Chọn ứng viên có dist nhỏ nhất để quyết định hướng di chuyển ban đầu khi rời IDLE
                int dist = Math.abs(candidate - floor);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = candidate;
                }
            }
        }
        return best != null ? best : floor;
    }

    private boolean hasOnboardDropoffLocked(int floor) {
        List<ActivePassenger> list = onboardPassengers.get(floor);
        return list != null && !list.isEmpty();
    }

    private boolean hasWaitingInDirectionLocked(int floor, Direction dir) {
        List<PassengerRequest> list = waitingPassengers.get(floor);
        if (list == null) {
            return false;
        }
        for (PassengerRequest req : list) {
            if (req.direction() == dir) {
                return true;
            }
        }
        return false;
    }

    private void cleanupStopAtFloorLocked(int floor) {
        if (!hasWaitingInDirectionLocked(floor, Direction.UP) && !hasOnboardInDirectionLocked(floor, Direction.UP)) {
            upStops.remove(floor);
        }
        if (!hasWaitingInDirectionLocked(floor, Direction.DOWN) && !hasOnboardInDirectionLocked(floor, Direction.DOWN)) {
            downStops.remove(floor);
        }
    }

    private boolean hasOnboardInDirectionLocked(int floor, Direction dir) {
        List<ActivePassenger> list = onboardPassengers.get(floor);
        if (list == null) {
            return false;
        }
        for (ActivePassenger active : list) {
            if (active.request.direction() == dir) {
                return true;
            }
        }
        return false;
    }

    private int countWaitingLocked() {
        int total = 0;
        for (List<PassengerRequest> list : waitingPassengers.values()) {
            total += list.size();
        }
        return total;
    }

    private int countOnboardLocked() {
        int total = 0;
        for (List<ActivePassenger> list : onboardPassengers.values()) {
            total += list.size();
        }
        return total;
    }

    private StateLog createStateLogLocked() {
        // pendingCount = countWaitingLocked() + countOnboardLocked()
        // Tổng số hành khách thang đang phụ trách (đang chờ đón + đang trong cabin) tại thời điểm ghi log
        return new StateLog(
                LocalDateTime.now(),
                elevatorId,
                currentFloor,
                state,
                direction,
                countWaitingLocked() + countOnboardLocked()
        );
    }

    private void notifyStateChanged(StateLog log) {
        for (EventListener listener : listeners) {
            listener.onStateChanged(log);
        }
    }

    private static final class PickedEvent {
        private final PassengerRequest request;
        private final long waitTimeMs;

        private PickedEvent(PassengerRequest request, long waitTimeMs) {
            this.request = request;
            this.waitTimeMs = waitTimeMs;
        }
    }
}