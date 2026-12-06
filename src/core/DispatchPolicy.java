package core;

import model.Direction;
import model.ElevatorState;

import java.util.List;

public interface DispatchPolicy {

    String name();

    ElevatorController selectElevator(List<ElevatorController> elevators, int fromFloor, int toFloor);

    // Chien luoc mac dinh: cham diem ket hop khoang cach + huong di chuyen + tai dang cho
    static DispatchPolicy smartNearest() {
        return new NearestSmartPolicy();
    }

    // Chien luoc du phong: uu tien thang it tai nhat, hoa thi chon thang gan nhat
    static DispatchPolicy leastLoaded() {
        return new LeastLoadedPolicy();
    }

    final class NearestSmartPolicy implements DispatchPolicy {

        @Override
        public String name() {
            return "NearestSmartPolicy";
        }

        @Override
        public ElevatorController selectElevator(List<ElevatorController> elevators, int fromFloor, int toFloor) {
            if (elevators == null || elevators.isEmpty()) {
                throw new IllegalArgumentException("Danh sach thang may khong duoc rong");
            }
            if (elevators.size() == 1) {
                return elevators.get(0);
            }

            Direction requestDir = toFloor > fromFloor ? Direction.UP : Direction.DOWN;
            ElevatorController bestElevator = elevators.get(0);
            int bestScore = Integer.MAX_VALUE;

            for (ElevatorController elevator : elevators) {
                ElevatorController.Snapshot snapshot = elevator.getSnapshot();
                int score = computeScore(snapshot, fromFloor, requestDir);
                if (score < bestScore) {
                    bestScore = score;
                    bestElevator = elevator;
                }
            }
            return bestElevator;
        }

        /**
         * Tính điểm ưu tiên (score) để chọn thang máy phù hợp nhất (điểm càng thấp càng ưu tiên).
         *
         * Công thức tổng quát:
         *   score = (distance * 10) + (pendingLoad * 15) + adjustment
         *
         * Giải thích các thành phần:
         * - distance = |currentFloor - fromFloor|:
         *     Khoảng cách số tầng giữa vị trí hiện tại của thang (s.currentFloor())
         *     và tầng khách gọi (fromFloor).
         * - distance * 10:
         *     Chi phí khoảng cách (trọng số 10 điểm / mỗi tầng cách biệt).
         * - s.pendingLoad() * 15:
         *     Chi phí tải hiện tại (trọng số 15 điểm / mỗi khách đang chờ hoặc đang trong cabin),
         *     trọng số lớn hơn khoảng cách để tránh dồn quá nhiều khách vào một thang.
         * - adjustment (hệ số thưởng/phạt theo trạng thái và hướng di chuyển):
         *     + (-5)  : Thưởng nếu thang đang IDLE và không có tải (pendingLoad == 0).
         *     + (-8)  : Thưởng nếu thang đi cùng hướng với yêu cầu và đang thuận đường (onTheWay == true).
         *     + (+25) : Phạt nếu thang đi cùng hướng nhưng đã vượt qua tầng gọi (onTheWay == false),
         *               phải chạy hết hành trình rồi mới quay lại đón.
         *     + (+20) : Phạt nếu thang đang đi ngược hướng với yêu cầu (direction != NONE và != requestDir).
         */
        private int computeScore(ElevatorController.Snapshot s, int fromFloor, Direction requestDir) {
            // Khoảng cách tuyệt đối giữa tầng hiện tại của thang và tầng gọi: |currentFloor - fromFloor|
            int distance = Math.abs(s.currentFloor() - fromFloor);
            // Điểm cơ bản = (khoảng cách * trọng số khoảng cách 10) + (tải đang chờ * trọng số tải 15)
            int score = distance * 10 + s.pendingLoad() * 15;

            if (s.state() == ElevatorState.IDLE && s.pendingLoad() == 0) {
                score -= 5; // Thưởng -5 điểm cho thang đang rảnh hoàn toàn
            } else if (s.direction() == requestDir) {
                // Điều kiện thuận đường: đi LÊN thì thang phải ở <= tầng gọi; đi XUỐNG thì thang phải ở >= tầng gọi
                boolean onTheWay = (requestDir == Direction.UP && s.currentFloor() <= fromFloor)
                        || (requestDir == Direction.DOWN && s.currentFloor() >= fromFloor);
                score += onTheWay ? -8 : 25; // Thuận đường thưởng -8; đã đi lố phạt +25
            } else if (s.direction() != Direction.NONE) {
                score += 20; // Đi ngược hướng phạt +20
            }
            return score;
        }
    }

    final class LeastLoadedPolicy implements DispatchPolicy {

        @Override
        public String name() {
            return "LeastLoadedPolicy";
        }

        @Override
        public ElevatorController selectElevator(List<ElevatorController> elevators, int fromFloor, int toFloor) {
            if (elevators == null || elevators.isEmpty()) {
                throw new IllegalArgumentException("Danh sach thang may khong duoc rong");
            }
            if (elevators.size() == 1) {
                return elevators.get(0);
            }

            ElevatorController bestElevator = elevators.get(0);
            ElevatorController.Snapshot bestSnapshot = bestElevator.getSnapshot();

            for (int i = 1; i < elevators.size(); i++) {
                ElevatorController candidate = elevators.get(i);
                ElevatorController.Snapshot snap = candidate.getSnapshot();

                // Công thức khoảng cách tầng: dist = |currentFloor - fromFloor|
                // - bestDist: khoảng cách từ thang tốt nhất hiện tại (bestSnapshot.currentFloor()) đến tầng gọi (fromFloor)
                // - candDist: khoảng cách từ thang ứng viên (snap.currentFloor()) đến tầng gọi (fromFloor)
                // Dùng làm tiêu chí phụ (tie-breaker) khi hai thang có cùng pendingLoad
                int bestDist = Math.abs(bestSnapshot.currentFloor() - fromFloor);
                int candDist = Math.abs(snap.currentFloor() - fromFloor);

                if (snap.pendingLoad() < bestSnapshot.pendingLoad()
                        || (snap.pendingLoad() == bestSnapshot.pendingLoad() && candDist < bestDist)) {
                    bestElevator = candidate;
                    bestSnapshot = snap;
                }
            }
            return bestElevator;
        }
    }
}