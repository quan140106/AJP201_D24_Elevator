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

        // Diem cang thap cang uu tien chon
        private int computeScore(ElevatorController.Snapshot s, int fromFloor, Direction requestDir) {
            int distance = Math.abs(s.currentFloor() - fromFloor);
            int score = distance * 10 + s.pendingLoad() * 15;

            if (s.state() == ElevatorState.IDLE && s.pendingLoad() == 0) {
                score -= 5;
            } else if (s.direction() == requestDir) {
                boolean onTheWay = (requestDir == Direction.UP && s.currentFloor() <= fromFloor)
                        || (requestDir == Direction.DOWN && s.currentFloor() >= fromFloor);
                score += onTheWay ? -8 : 25;
            } else if (s.direction() != Direction.NONE) {
                score += 20;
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