package media.btgn.wandblick;

/** Daily time window that may span midnight. Pure Java. */
public final class QuietHours {
    private QuietHours() {}

    /** @return minutes since midnight, or -1 if the text is not a valid time */
    public static int parse(String text) {
        if (text == null || !text.trim().matches("([01]?\\d|2[0-3]):[0-5]\\d")) return -1;
        String[] parts = text.trim().split(":");
        return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
    }

    public static boolean contains(int from, int to, int now) {
        if (from < 0 || to < 0 || from == to) return false;
        return from < to ? now >= from && now < to : now >= from || now < to;
    }
}
