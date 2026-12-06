package core;

import config.Config;

public class ElevatorWorker implements Runnable {

    private final ElevatorController controller;

    public ElevatorWorker(ElevatorController controller) {
        this.controller = controller;
    }

    @Override
    public void run() {
        try {
            while (controller.isRunning()) {
                // Neu khong co yeu cau -> chuyen sang IDLE va ngu bang wait()
                if (controller.transitionToIdleIfNoWork()) {
                    controller.waitForWork();
                    continue;
                }

                ElevatorController.Action action = controller.decideNextAction();

                if (action == ElevatorController.Action.SHUTDOWN) {
                    break;
                }

                if (action == ElevatorController.Action.IDLE) {
                    continue;
                }

                if (action == ElevatorController.Action.STOP_HERE) {
                    controller.openDoorAtCurrentFloor();
                    Thread.sleep(Config.DOOR_OPEN_MS);
                    controller.processStopAtCurrentFloor();
                } else if (action == ElevatorController.Action.MOVE_UP
                        || action == ElevatorController.Action.MOVE_DOWN) {
                    Thread.sleep(Config.FLOOR_TRAVEL_MS);
                    controller.completeFloorStep(action);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}