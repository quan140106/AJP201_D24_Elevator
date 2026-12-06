package analytics;

import config.Config;
import model.TripStat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Cong cu doc lai va phan tich chuyen sau 2 tep CSV (trip_stats.csv & state_log.csv)
 * bang Java Streams & Collectors: thong ke theo tung thang may, tinh trung vi (median) va P95.
 */
public class CsvReportAnalyzer {

    public static List<TripStat> loadTripStats(Path csvPath) throws IOException {
        if (!Files.exists(csvPath)) {
            return List.of();
        }
        try (var lines = Files.lines(csvPath, StandardCharsets.UTF_8)) {
            return lines.skip(1)
                    .map(String::trim)
                    .filter(line -> !line.isEmpty())
                    .map(CsvReportAnalyzer::parseTripLine)
                    .toList();
        }
    }

    private static TripStat parseTripLine(String line) {
        String[] p = line.split(",");
        if (p.length < 7) {
            throw new IllegalArgumentException("Dong trip_stats.csv khong hop le: " + line);
        }
        return new TripStat(
                Long.parseLong(p[0].trim()),
                p[1].trim(),
                Integer.parseInt(p[2].trim()),
                Integer.parseInt(p[3].trim()),
                Long.parseLong(p[4].trim()),
                Long.parseLong(p[5].trim()),
                Integer.parseInt(p[6].trim())
        );
    }

    public static Map<String, Long> countStatesFromLog(Path stateLogPath) throws IOException {
        if (!Files.exists(stateLogPath)) {
            return Map.of();
        }
        try (var lines = Files.lines(stateLogPath, StandardCharsets.UTF_8)) {
            return lines.skip(1)
                    .map(String::trim)
                    .filter(line -> !line.isEmpty())
                    .map(line -> line.split(","))
                    .filter(cols -> cols.length >= 4)
                    .collect(Collectors.groupingBy(
                            cols -> cols[3].trim(),
                            TreeMap::new,
                            Collectors.counting()
                    ));
        }
    }

    public static Map<Integer, LongSummaryStatistics> groupWaitTimeByElevator(List<TripStat> trips) {
        return trips.stream()
                .collect(Collectors.groupingBy(
                        TripStat::elevatorId,
                        TreeMap::new,
                        Collectors.summarizingLong(TripStat::waitTimeMs)
                ));
    }

    public static double computePercentile(List<Long> sortedValues, double percentile) {
        if (sortedValues.isEmpty()) {
            return 0.0;
        }
        if (sortedValues.size() == 1) {
            return sortedValues.get(0);
        }
        double rank = (percentile / 100.0) * (sortedValues.size() - 1);
        int low = (int) Math.floor(rank);
        int high = (int) Math.ceil(rank);
        if (low == high) {
            return sortedValues.get(low);
        }
        double weight = rank - low;
        return sortedValues.get(low) * (1.0 - weight) + sortedValues.get(high) * weight;
    }

    public static String buildAnalysisReport(Path tripCsv, Path stateLogCsv) throws IOException {
        List<TripStat> trips = loadTripStats(tripCsv);
        Map<String, Long> stateCounts = countStatesFromLog(stateLogCsv);

        StringBuilder sb = new StringBuilder();
        sb.append("================ PHAN TICH CHUYEN SAU DU LIEU CSV ================\n");
        sb.append("Tep TripStats : ").append(tripCsv.toAbsolutePath()).append("\n");
        sb.append("Tep StateLog  : ").append(stateLogCsv.toAbsolutePath()).append("\n");
        sb.append("Tong so chuyen: ").append(trips.size()).append("\n");

        if (!trips.isEmpty()) {
            List<Long> sortedWaits = trips.stream().map(TripStat::waitTimeMs).sorted().toList();
            List<Long> sortedTravels = trips.stream().map(TripStat::travelTimeMs).sorted().toList();

            LongSummaryStatistics waitSum = trips.stream()
                    .collect(Collectors.summarizingLong(TripStat::waitTimeMs));
            LongSummaryStatistics travelSum = trips.stream()
                    .collect(Collectors.summarizingLong(TripStat::travelTimeMs));

            sb.append(String.format("WaitTime (ms)   : TB=%.1f | Median=%.1f | P95=%.1f | Min=%d | Max=%d%n",
                    waitSum.getAverage(),
                    computePercentile(sortedWaits, 50.0),
                    computePercentile(sortedWaits, 95.0),
                    waitSum.getMin(),
                    waitSum.getMax()));
            sb.append(String.format("TravelTime (ms) : TB=%.1f | Median=%.1f | P95=%.1f | Min=%d | Max=%d%n",
                    travelSum.getAverage(),
                    computePercentile(sortedTravels, 50.0),
                    computePercentile(sortedTravels, 95.0),
                    travelSum.getMin(),
                    travelSum.getMax()));

            sb.append("\n--- Thong ke theo tung thang may (Elevator ID) ---\n");
            Map<Integer, LongSummaryStatistics> byElevator = groupWaitTimeByElevator(trips);
            for (Map.Entry<Integer, LongSummaryStatistics> e : byElevator.entrySet()) {
                LongSummaryStatistics s = e.getValue();
                sb.append(String.format("  Elevator#%d: %d chuyen | Cho TB=%.1f ms | Min=%d ms | Max=%d ms%n",
                        e.getKey(), s.getCount(), s.getAverage(), s.getMin(), s.getMax()));
            }
        }

        if (!stateCounts.isEmpty()) {
            sb.append("\n--- Phan bo trang thai trong state_log.csv ---\n");
            stateCounts.forEach((state, count) ->
                    sb.append(String.format("  %-12s: %d lan%n", state, count)));
        }
        sb.append("==================================================================\n");
        return sb.toString();
    }

    public static void main(String[] args) throws IOException {
        Path tripCsv = args.length >= 1 ? Paths.get(args[0]) : Paths.get(Config.TRIP_STATS_CSV);
        Path stateCsv = args.length >= 2 ? Paths.get(args[1]) : Paths.get(Config.STATE_LOG_CSV);
        System.out.println(buildAnalysisReport(tripCsv, stateCsv));
    }
}
