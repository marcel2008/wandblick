import media.btgn.wandblick.MotionDetector;
import media.btgn.wandblick.QuietHours;
import java.util.Random;

/** Run: javac -d build/test src/media/btgn/wandblick/{MotionDetector,QuietHours}.java test/LogicTest.java && java -cp build/test LogicTest */
public class LogicTest {
    static final int W = 320, H = 240;
    static final Random R = new Random(42);
    static int failed;

    /** Textured room, optional person-sized blob, sensor noise, brightness offset. */
    static byte[] frame(int personX, int personW, double noise, double offset) {
        byte[] f = new byte[W * H * 3 / 2];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            double v = 90 + 40 * Math.sin(x / 23.0) + 25 * Math.cos(y / 17.0);
            if (personW > 0 && x >= personX && x < personX + personW && y > 70) v = 45;
            v += offset + R.nextGaussian() * noise;
            f[y * W + x] = (byte) Math.max(0, Math.min(255, (int) v));
        }
        return f;
    }

    static MotionDetector ready(int level, double noise) {
        MotionDetector d = new MotionDetector();
        d.setLevel(level);
        for (int i = 0; i < 12; i++) d.process(frame(0, 0, noise, 0), W, H);
        return d;
    }

    static void check(String name, boolean ok) {
        System.out.println((ok ? "OK    " : "FAIL  ") + name);
        if (!ok) failed++;
    }

    public static void main(String[] a) {
        for (int level = 1; level <= 5; level++) {
            MotionDetector d = ready(level, 12);
            boolean hit = false;
            for (int i = 0; i < 400; i++) hit |= d.process(frame(0, 0, 12, 0), W, H);
            check("level " + level + ": static noisy room stays quiet", !hit);

            d = ready(level, 6);
            int first = -1;
            for (int i = 0; i < 16; i++) if (d.process(frame(i * 18, 60, 6, 0), W, H) && first < 0) first = i + 1;
            check("level " + level + ": person walking by detected (frame " + first + ")", first > 0 && first <= 4);

            d = ready(level, 6);
            hit = false;
            for (int i = 0; i < 40; i++) hit |= d.process(frame(0, 0, 6, Math.min(30, i * 3)), W, H);
            check("level " + level + ": slow exposure drift ignored", !hit);
        }
        MotionDetector d = ready(3, 6);
        boolean hit = false;
        for (int i = 0; i < 20; i++) hit |= d.process(frame(0, 0, 6, 45), W, H);
        check("level 3: light switched on evenly ignored", !hit);
        d = ready(5, 6);
        int first = -1;
        for (int i = 0; i < 16; i++) if (d.process(frame(i * 4, 22, 6, 0), W, H) && first < 0) first = i + 1;
        check("level 5: distant slow person detected (frame " + first + ")", first > 0);
        check("too small buffer ignored", !new MotionDetector().process(new byte[10], W, H));

        check("time parsing", QuietHours.parse("23:00") == 1380 && QuietHours.parse("6:05") == 365
                && QuietHours.parse("24:00") == -1 && QuietHours.parse("abc") == -1);
        check("over midnight", QuietHours.contains(1380, 360, 1400) && QuietHours.contains(1380, 360, 10)
                && !QuietHours.contains(1380, 360, 360) && !QuietHours.contains(1380, 360, 720));
        check("same day", QuietHours.contains(600, 660, 600) && !QuietHours.contains(600, 660, 660));
        System.out.println(failed == 0 ? "ALL PASSED" : failed + " FAILED");
        System.exit(failed);
    }
}
