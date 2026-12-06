package config;

public final class Config {
    private Config() {
    }

    // Cấu hình mạng TCP
    public static final String HOST = "127.0.0.1";
    public static final int PORT = 9090;
    public static final int MAX_CLIENT_THREADS = 16;

    // Cấu hình tòa nhà và thang máy
    public static final int MIN_FLOOR = 1;
    public static final int MAX_FLOOR = 10;
    public static final int INITIAL_FLOOR = 1;
    public static final int ELEVATOR_COUNT = 2; // ve 1 thang doi thanh 1

    // Thời gian mô phỏng (mili-giây)
    public static final long FLOOR_TRAVEL_MS = 600;
    public static final long DOOR_OPEN_MS = 800;

    // Đường dẫn lưu dữ liệu CSV
    public static final String DATA_DIR = "data";
    public static final String STATE_LOG_CSV = "data/state_log.csv";
    public static final String TRIP_STATS_CSV = "data/trip_stats.csv";

    public static boolean isValidFloor(int floor) {
        return floor >= MIN_FLOOR && floor <= MAX_FLOOR;
    }
}