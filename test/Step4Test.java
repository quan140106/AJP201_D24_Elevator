import analytics.StatsService;
import core.ElevatorController;
import core.ElevatorWorker;
import model.PassengerRequest;
import model.StateLog;
import model.TripStat;

import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;

public class Step4Test {

    public static void main(String[] args) throws Exception {
        System.out.println("=== KIEM THU BUOC 4: STATSSERVICE, STREAMS VA XUAT CSV ===");

        ElevatorController controller = new ElevatorController(1);
        StatsService statsService = new StatsService();

        controller.addEventListener(new ElevatorController.EventListener() {
            @Override
            public void onStateChanged(StateLog log) {
                statsService.recordStateLog(log);
            }

            @Override
            public void onPassengerPickedUp(int elevatorId, PassengerRequest request, long waitTimeMs) {
                System.out.printf("  >>> DON Req#%d (%s) tai tang %d | wait=%d ms%n",
                        request.requestId(), request.clientName(), request.fromFloor(), waitTimeMs);
            }

            @Override
            public void onPassengerDroppedOff(int elevatorId, TripStat tripStat) {
                statsService.recordTripStat(tripStat);
                System.out.printf("  <<< TRA Req#%d (%s) tai tang %d | wait=%d ms | travel=%d ms%n",
                        tripStat.requestId(), tripStat.clientName(), tripStat.toFloor(),
                        tripStat.waitTimeMs(), tripStat.travelTimeMs());
            }
        });

        Thread worker = new Thread(new ElevatorWorker(controller), "Step4-Worker");
        worker.start();

        // Gui 4 yeu cau: co 2 khach cung goi tu tang 3 de test nhom theo fromFloor
        controller.submitRequest("Client-1", 1, 4);
        controller.submitRequest("Client-2", 3, 6);
        controller.submitRequest("Client-3", 3, 5);
        controller.submitRequest("Client-4", 5, 2);

        long deadline = System.currentTimeMillis() + 25000;
        while ((statsService.getTripStatsSnapshot().size() < 4 || controller.hasPendingWork())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
        }

        // Cho thang ve trang thai IDLE
        Thread.sleep(300);
        controller.shutdown();
        worker.join(2000);

        statsService.exportAllToCsv();

        // In bao cao chi tiet va chuoi gon (dung cho lenh STATS qua TCP)
        System.out.println(statsService.formatDetailedReport());
        System.out.println("Chuoi STATS TCP:\n" + statsService.getCompactSummary());

        // Doc nguoc 2 tep CSV de kiem tra
        List<String> stateCsvLines = statsService.readStateLogCsv();
        List<String> tripCsvLines = statsService.readTripStatsCsv();

        System.out.println("\n--- Kiem tra doc tep CSV ---");
        System.out.println("So dong data/state_log.csv  (gom header): " + stateCsvLines.size());
        System.out.println("So dong data/trip_stats.csv (gom header): " + tripCsvLines.size());
        System.out.println("Noi dung data/trip_stats.csv:");
        for (String line : tripCsvLines) {
            System.out.println("  " + line);
        }

        // Xac nhan dieu kien dat chuan
        LongSummaryStatistics waitSummary = statsService.getWaitTimeSummary();
        LongSummaryStatistics travelSummary = statsService.getTravelTimeSummary();
        Map<Integer, LongSummaryStatistics> byFloor = statsService.getWaitStatsByFromFloor();

        boolean okTrips = waitSummary.getCount() == 4;
        boolean okTravel = travelSummary.getMin() > 0;
        boolean okGroupFloor3 = byFloor.containsKey(3) && byFloor.get(3).getCount() == 2;
        boolean okStateCsv = stateCsvLines.size() > 5;
        boolean okTripCsv = tripCsvLines.size() == 5; // 1 header + 4 chuyen

        if (okTrips && okTravel && okGroupFloor3 && okStateCsv && okTripCsv) {
            System.out.println("\n=== BUOC 4 THANH CONG ===");
        } else {
            System.out.println("\n=== BUOC 4 CHUA DAT: okTrips=" + okTrips
                    + ", okTravel=" + okTravel
                    + ", okGroupFloor3=" + okGroupFloor3
                    + ", okStateCsv=" + okStateCsv
                    + ", okTripCsv=" + okTripCsv + " ===");
        }
    }
}