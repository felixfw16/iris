package id.sahabatnetra.app;

import java.util.Arrays;

/**
 * Walking cue from one metric depth map (TIPSv2, metres, row-major size x size).
 *
 * The lower part of the frame (where obstacles at body height and the floor ahead appear
 * when the phone is held at chest height) is split into five sectors. Each sector's
 * clearance is the 5th percentile of its depth, so one near object counts even when most
 * pixels show the far wall. The cue never says the way is safe: glass, holes and drops
 * are invisible to depth and are left to the Gemma hazard check.
 */
public final class PathGuide {
    public static final int CLEAR = 0, CAUTION = 1, STOP = 2;
    private static final int SECTORS = 5;
    // Walking ~1 m/s plus ~1 s of processing and speech: a stop below 0.9 m came too late.
    private static final double STOP_METERS = 1.2, CAUTION_METERS = 2.0, STEER_MARGIN = .7;
    /** Clearance reported for a sector without readings (ARCore and TIPSv2 read up to ~8 m). */
    public static final double FAR = 8;

    /** A spoken cue; [level] is CLEAR, CAUTION or STOP. [meters] are the sector clearances. */
    public static final class Cue {
        public final int level;
        public final String text;
        public final double[] meters;
        public Cue(int level, String text, double[] meters) { this.level = level; this.text = text; this.meters = meters; }
    }

    private PathGuide() {}

    public static Cue cue(float[] depth, int size) { return cue(depth, size, size); }

    /** Monocular depth (no floor information): the lower band holds body-height obstacles. */
    public static Cue cue(float[] depth, int width, int height) { return cue(depth, width, height, .40, .90); }

    /**
     * [depth] is row-major [width] x [height]; zero or negative values mean unknown. With an
     * obstacle-only map (floor already removed, as ARCore allows) the whole frame can be used.
     */
    public static Cue cue(float[] depth, int width, int height, double topShare, double bottomShare) {
        double[] clearance = new double[SECTORS];
        int top = (int) (height * topShare), bottom = (int) (height * bottomShare);
        for (int sector = 0; sector < SECTORS; sector++) {
            int left = sector * width / SECTORS, right = (sector + 1) * width / SECTORS;
            float[] values = new float[(bottom - top) * (right - left)];
            int count = 0;
            for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) {
                float value = depth[y * width + x];
                if (Float.isFinite(value) && value > .2f) values[count++] = value;
            }
            // Too few readings: nothing measured there. Treat it as open up to FAR, never as a wall.
            if (count < values.length / 50 + 1) { clearance[sector] = FAR; continue; }
            Arrays.sort(values, 0, count);
            clearance[sector] = Math.min(FAR, values[(int) (count * .05)]);
        }
        return decide(clearance);
    }

    /**
     * The cue for five sector clearances (left to right, metres, FAR = no readings). Walking
     * mode feeds it the per-sector median of the last frames so one noisy frame cannot flip it.
     */
    public static Cue decide(double[] clearance) {
        double ahead = clearance[2];
        // FAR is a placeholder for "no readings", never a distance to speak.
        if (ahead >= FAR && (clearance[1] < FAR || clearance[3] < FAR))
            return new Cue(CLEAR, "Depan belum terbaca, gerakkan pelan.", clearance);
        if (ahead >= FAR && clearance[1] >= FAR && clearance[3] >= FAR)
            // No data is not a clear path: never say "Lurus" when nothing was measured.
            return new Cue(CLEAR, "Jarak belum terbaca, gerakkan pelan.", clearance);
        double left = Math.max(clearance[0], clearance[1]), right = Math.max(clearance[3], clearance[4]);
        String side = left >= right ? "kiri" : "kanan";
        double best = Math.max(left, right);
        String distance = SpatialGuide.meters(ahead);
        if (ahead < STOP_METERS) {
            // Short sentences: the cue must finish before the next step.
            String way = best >= CAUTION_METERS ? " Lega di " + side + "." : " Kiri kanan juga dekat.";
            return new Cue(STOP, "Berhenti, halangan " + distance + " meter." + way, clearance);
        }
        if (ahead < CAUTION_METERS) {
            String way = best > ahead + STEER_MARGIN ? " Geser " + side + "." : "";
            return new Cue(CAUTION, "Pelan, halangan " + distance + " meter." + way, clearance);
        }
        if (best > ahead + STEER_MARGIN * 2 && ahead < 3) return new Cue(CLEAR, "Lurus, " + distance + " meter. Lega di " + side + ".", clearance);
        return new Cue(CLEAR, "Lurus, halangan " + distance + " meter.", clearance);
    }
}
