package model;

public record TripStat(
        long requestId,
        String clientName,
        int fromFloor,
        int toFloor,
        long waitTimeMs,
        long travelTimeMs,
        int elevatorId
) {
}