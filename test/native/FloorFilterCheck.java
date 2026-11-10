import id.sahabatnetra.app.FloorFilter;

public final class FloorFilterCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        // Camera 1.2 m above the floor, level, looking down -Z (identity rotation).
        int w = 80, h = 60;
        float fx = 60, fy = 60, cx = w / 2f, cy = h / 2f;
        float[] pose = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 1.2f, 0, 1};
        float[] depth = new float[w * h];
        for (int v = 0; v < h; v++) for (int u = 0; u < w; u++) {
            double ray = (v - cy) / fy; // downward slope of the ray
            // Lower half sees the floor (y = 0) until 6 m; a box 0.5 m tall stands 2 m ahead in the centre.
            double floorDepth = ray > 0 ? 1.2 / ray : 99;
            double boxTop = (1.2 - .5) / 2.0; // ray slope that just reaches the box top at 2 m
            boolean box = u >= 30 && u < 50 && ray >= boxTop;
            double d = box ? Math.min(2.0, floorDepth) : Math.min(floorDepth, 6);
            depth[v * w + u] = (float) d;
        }
        float[] obstacles = FloorFilter.obstacles(depth, w, h, fx, fy, cx, cy, pose);
        int floorKept = 0, boxKept = 0, boxPixels = 0;
        for (int v = 0; v < h; v++) for (int u = 0; u < w; u++) {
            int i = v * w + u;
            double ray = (v - cy) / fy;
            boolean box = u >= 30 && u < 50 && ray >= (1.2 - .5) / 2.0 && 1.2 / ray > 2.0;
            if (box) { boxPixels++; if (Math.abs(obstacles[i] - 2.0) < .2) boxKept++; }
            else if (ray > .25 && u < 20 && obstacles[i] > 0) floorKept++;
        }
        check(floorKept == 0, "floor pixels kept: " + floorKept);
        check(boxPixels > 0 && boxKept > boxPixels * .8, "box kept " + boxKept + "/" + boxPixels);
        // Unknown depth stays unknown.
        float[] empty = FloorFilter.obstacles(new float[w * h], w, h, fx, fy, cx, cy, pose);
        boolean allZero = true;
        for (float value : empty) if (value != 0) allZero = false;
        check(allZero, "unknown depth must stay 0");
        System.out.println("FloorFilter: " + count + " checks passed");
    }
}
