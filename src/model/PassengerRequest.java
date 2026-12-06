package model;

import java.time.Instant;

public record PassengerRequest(
        long requestId,
        String clientName,
        int fromFloor,
        int toFloor,
        Instant createdAt
) {
    public Direction direction() {
        if (toFloor > fromFloor) {
            return Direction.UP;
        }
        if (toFloor < fromFloor) {
            return Direction.DOWN;
        }
        return Direction.NONE;
    }
}