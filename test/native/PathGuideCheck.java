import id.sahabatnetra.app.PathGuide;

public final class PathGuideCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    /** Depth map with the lower part of each of five sectors set to the given metres. */
    private static float[] scene(double... sectors) {
        int size = 100;
        float[] depth = new float[size * size];
        java.util.Arrays.fill(depth, 6f);
        for (int y = 40; y < 90; y++) for (int x = 0; x < size; x++) depth[y * size + x] = (float) sectors[x * 5 / size];
        return depth;
    }
    public static void main(String[] args) {
        PathGuide.Cue cue = PathGuide.cue(scene(3, 3, .6, 3, 3), 100);
        check(cue.level == PathGuide.STOP && cue.text.startsWith("Berhenti, halangan 0,6 meter"), cue.text);
        check(cue.text.endsWith("Lega di kiri."), cue.text);

        cue = PathGuide.cue(scene(.7, .7, .6, 2.5, 3), 100);
        check(cue.text.endsWith("Lega di kanan."), cue.text);

        cue = PathGuide.cue(scene(.5, .6, .6, .7, .5), 100);
        check(cue.level == PathGuide.STOP && cue.text.endsWith("Kiri kanan juga dekat."), cue.text);

        // Caution below 2 m, stop below 1.2 m (walking speed plus processing and speech).
        cue = PathGuide.cue(scene(3, 3, 1.5, 1.6, 1.4), 100);
        check(cue.level == PathGuide.CAUTION && cue.text.equals("Pelan, halangan 1,5 meter. Geser kiri."), cue.text);

        cue = PathGuide.cue(scene(1.8, 1.8, 1.5, 1.8, 1.8), 100);
        check(cue.level == PathGuide.CAUTION && cue.text.equals("Pelan, halangan 1,5 meter."), cue.text);

        cue = PathGuide.cue(scene(3, 3, 1.1, 3, 3), 100);
        check(cue.level == PathGuide.STOP, "1.1 m is a stop: " + cue.text);

        cue = PathGuide.cue(scene(4, 4, 4, 4, 4), 100);
        check(cue.level == PathGuide.CLEAR && cue.text.equals("Lurus, halangan 4,0 meter."), cue.text);
        check(!cue.text.contains("aman"), "never claims the way is safe");

        // One near object in a sector counts even when most of it is far (5th percentile).
        float[] depth = scene(4, 4, 4, 4, 4);
        for (int y = 60; y < 70; y++) for (int x = 45; x < 55; x++) depth[y * 100 + x] = .7f;
        cue = PathGuide.cue(depth, 100);
        check(cue.level == PathGuide.STOP, cue.text);
        // ARCore depth is not square (e.g. 90 x 160 upright); 0 means unknown.
        float[] tall = new float[90 * 160];
        java.util.Arrays.fill(tall, 0f);
        for (int y = 64; y < 144; y++) for (int x = 0; x < 90; x++) tall[y * 90 + x] = x >= 36 && x < 54 ? .6f : 3f;
        cue = PathGuide.cue(tall, 90, 160);
        check(cue.level == PathGuide.STOP && cue.text.startsWith("Berhenti, halangan 0,6 meter"), cue.text);
        // No readings at all (ARCore warming up, or floor removed) must not shout stop.
        float[] none = new float[100 * 100];
        cue = PathGuide.cue(none, 100, 100);
        check(cue.level == PathGuide.CLEAR && cue.text.equals("Jarak belum terbaca, gerakkan pelan."), cue.text);
        // Obstacle-only map over the full frame: a box at 0.8 m in the centre stops the walker.
        float[] obstacles = new float[100 * 100];
        for (int y = 10; y < 30; y++) for (int x = 45; x < 55; x++) obstacles[y * 100 + x] = .8f;
        cue = PathGuide.cue(obstacles, 100, 100, 0, 1);
        check(cue.level == PathGuide.STOP && cue.text.endsWith("Lega di kiri."), cue.text);
        // Sides measured but nothing straight ahead: never speak the 8 m placeholder.
        float[] sides = new float[100 * 100];
        for (int y = 40; y < 90; y++) for (int x = 0; x < 100; x++) sides[y * 100 + x] = x < 40 || x >= 60 ? 2f : 0f;
        cue = PathGuide.cue(sides, 100, 100);
        check(cue.text.equals("Depan belum terbaca, gerakkan pelan."), cue.text);
        // decide() gives the same cue as cue() for the same clearances.
        cue = PathGuide.decide(new double[]{3, 3, .6, 3, 3});
        check(cue.level == PathGuide.STOP && cue.text.startsWith("Berhenti, halangan 0,6 meter"), cue.text);
        System.out.println("PathGuide: " + count + " checks passed");
    }
}
