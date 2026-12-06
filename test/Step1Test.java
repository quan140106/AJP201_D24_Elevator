import config.Config;
import exception.InvalidFloorException;
import exception.ProtocolException;
import model.Direction;
import model.ElevatorState;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.time.Instant;
import java.time.LocalDateTime;

public class Step1Test {
    private static void validateFloor(int floor) throws InvalidFloorException {
        if (!Config.isValidFloor(floor)) {
            throw new InvalidFloorException(
                    "Tang khong hop le: " + floor + " (cho phep tu " + Config.MIN_FLOOR + " den " + Config.MAX_FLOOR + ")"
            );
        }
    }

    private static void validateCommand(String cmd) throws ProtocolException {
        if (cmd == null || !cmd.startsWith("CALL ")) {
            throw new ProtocolException("Lenh sai dinh dang: " + cmd);
        }
    }

    public static void main(String[] args) {
        System.out.println("=== KIEM THU BUOC 1 ===");
        System.out.println("Config: HOST=" + Config.HOST + ", PORT=" + Config.PORT
                + ", FLOORS=" + Config.MIN_FLOOR + ".." + Config.MAX_FLOOR);

        PassengerRequest req = new PassengerRequest(1L, "Client-1", 2, 7, Instant.now());
        System.out.println("Request: " + req + " | Direction=" + req.direction());

        TripStat stat = new TripStat(1L, "Client-1", 2, 7, 1200L, 3000L, 1);
        System.out.println("TripStat: " + stat);

        StateLog log = new StateLog(LocalDateTime.now(), 1, 2, ElevatorState.MOVING_UP, Direction.UP, 1);
        System.out.println("StateLog: " + log);

        try {
            validateFloor(99);
        } catch (InvalidFloorException e) {
            System.out.println("Bat thanh cong InvalidFloorException -> " + e.getMessage());
        }

        try {
            validateCommand("INVALID_CMD");
        } catch (ProtocolException e) {
            System.out.println("Bat thanh cong ProtocolException -> " + e.getMessage());
        }

        System.out.println("=== BUOC 1 THANH CONG ===");
    }
}