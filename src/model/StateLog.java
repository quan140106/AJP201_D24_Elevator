package model;

import java.time.LocalDateTime;

public record StateLog(
        LocalDateTime timestamp,
        int elevatorId,
        int floor,
        ElevatorState state,
        Direction direction,
        int pendingCount
) {
}