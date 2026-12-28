package media.btgn.wandblick;

import java.util.Arrays;

/**
 * Compares the brightness of a coarse grid with a slowly adapting reference.
 * Pure Java, so it can be tested without a device.
 */
public class MotionDetector {
    static final int COLS = 32;
    static final int ROWS = 24;
    private static final int CELLS = COLS * ROWS;
    private static final int WARMUP_FRAMES = 8;
    private static final int REQUIRED_HITS = 2;
    private static final float ADAPT = 0.3f;

    // Index = level 1..5
    private static final float[] CELL_DELTA = {0, 24, 17, 12, 9, 7};
    private static final float[] MIN_PERCENT = {0, 8f, 5f, 3f, 1.5f, 0.8f};

    private final float[] reference = new float[CELLS];
    private final float[] current = new float[CELLS];
    private final float[] diff = new float[CELLS];
    private final float[] sorted = new float[CELLS];
    private int level = 3;
    private int frames;
    private int hits;
    private float score;

    public synchronized void setLevel(int value) {
        level = Math.max(1, Math.min(5, value));
    }

    /** Forget the reference, e.g. after the camera or the display changed state. */
    public synchronized void reset() {
        frames = 0;
        hits = 0;
        score = 0;
    }

    /** Share of changed cells in percent. */
    public synchronized float getScore() {
        return score;
    }

    public synchronized float getThreshold() {
        return MIN_PERCENT[level];
    }

    /** @param luma frame whose first width*height bytes are the Y plane (NV21) */
    public synchronized boolean process(byte[] luma, int width, int height) {
        if (width < COLS || height < ROWS || luma.length < width * height) return false;
        average(luma, width, height);

        if (frames == 0) {
            System.arraycopy(current, 0, reference, 0, CELLS);
            frames = 1;
            return false;
        }
        for (int i = 0; i < CELLS; i++) diff[i] = current[i] - reference[i];

        // The median change is the global one: exposure control or a light being switched.
        System.arraycopy(diff, 0, sorted, 0, CELLS);
        Arrays.sort(sorted);
        float global = sorted[CELLS / 2];

        int changed = 0;
        for (int i = 0; i < CELLS; i++) {
            if (Math.abs(diff[i] - global) > CELL_DELTA[level]) changed++;
            reference[i] += diff[i] * ADAPT;
        }
        score = changed * 100f / CELLS;

        if (frames < WARMUP_FRAMES) {
            frames++;
            System.arraycopy(current, 0, reference, 0, CELLS);
            return false;
        }
        hits = score >= MIN_PERCENT[level] ? hits + 1 : 0;
        return hits >= REQUIRED_HITS;
    }

    private void average(byte[] luma, int width, int height) {
        for (int r = 0; r < ROWS; r++) {
            int y0 = r * height / ROWS, y1 = (r + 1) * height / ROWS;
            for (int c = 0; c < COLS; c++) {
                int x0 = c * width / COLS, x1 = (c + 1) * width / COLS;
                int sum = 0, count = 0;
                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        sum += luma[y * width + x] & 0xff;
                        count++;
                    }
                }
                current[r * COLS + c] = (float) sum / count;
            }
        }
    }
}
