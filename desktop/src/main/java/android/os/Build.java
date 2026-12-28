package android.os;

/** Answers version checks as a current phone would. */
public final class Build {
    public static final String MANUFACTURER = "Microsoft";
    public static final String MODEL = "Windows PC";
    public static final String DEVICE = "pc";
    public static final String HARDWARE = "pc";
    public static final String SOC_MODEL = "pc";
    public static final String FINGERPRINT = "windows/pc";

    public static final class VERSION {
        public static final int SDK_INT = 35;
        public static final int MEDIA_PERFORMANCE_CLASS = 35;
        public static final String RELEASE = "15";
    }

    public static final class VERSION_CODES {
        public static final int O = 26;
        public static final int P = 28;
        public static final int Q = 29;
        public static final int R = 30;
        public static final int S = 31;
        public static final int TIRAMISU = 33;
        public static final int UPSIDE_DOWN_CAKE = 34;
    }
}
