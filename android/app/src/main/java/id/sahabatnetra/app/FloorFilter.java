package id.sahabatnetra.app;

import java.util.Arrays;

/**
 * Removes the floor (and anything overhead) from an ARCore depth map using the camera pose,
 * the Android counterpart of Vision Assist's floor/wall mesh. Without it, the floor right in
 * front of a phone tilted down read as an obstacle at 0.7 m.
 *
 * ARCore conventions: depth is along the optical axis in metres; the camera looks down -Z with
 * +Y up in sensor orientation; the world frame is gravity-aligned with +Y up.
 */
public final class FloorFilter {
    /** Points this high above the floor count: kerbs and boxes, but not floor texture or noise. */
    static final double MIN_HEIGHT = .12;
    /** Up to head height; a shelf edge at 1.8 m still matters to a walker. */
    static final double MAX_HEIGHT = 2.0;
    /** Phone at chest height, used when no floor is visible (camera held level). */
    static final double CHEST_HEIGHT = 1.3;

    private FloorFilter() {}

    /**
     * @param depth  row-major metres in sensor orientation, 0 = unknown
     * @param pose   column-major 4x4 camera-to-world matrix (Pose.toMatrix)
     * @return       same layout: horizontal distance to obstacle points, 0 for floor/overhead/unknown
     */
    public static float[] obstacles(float[] depth, int width, int height, float fx, float fy, float cx, float cy, float[] pose) {
        int n = width * height;
        float[] worldY = new float[n], horizontal = new float[n];
        float camX = pose[12], camY = pose[13], camZ = pose[14];
        float[] lows = new float[n];
        int lowCount = 0;
        for (int v = 0; v < height; v++) for (int u = 0; u < width; u++) {
            int i = v * width + u;
            float d = depth[i];
            if (!(d > .1f)) { worldY[i] = Float.NaN; continue; }
            float x = (u - cx) / fx * d, y = -(v - cy) / fy * d, z = -d;
            float wx = pose[0] * x + pose[4] * y + pose[8] * z + camX;
            float wy = pose[1] * x + pose[5] * y + pose[9] * z + camY;
            float wz = pose[2] * x + pose[6] * y + pose[10] * z + camZ;
            worldY[i] = wy;
            horizontal[i] = (float) Math.hypot(wx - camX, wz - camZ);
            if (wy < camY - .5f) lows[lowCount++] = wy;
        }
        double floor = camY - CHEST_HEIGHT;
        // Enough points well below the camera: the floor is visible, measure it instead of guessing.
        if (lowCount > n / 20) {
            Arrays.sort(lows, 0, lowCount);
            floor = lows[(int) (lowCount * .10)];
        }
        float[] result = new float[n];
        for (int i = 0; i < n; i++) {
            if (Float.isNaN(worldY[i])) continue;
            double above = worldY[i] - floor;
            if (above >= MIN_HEIGHT && above <= MAX_HEIGHT) result[i] = horizontal[i];
        }
        return result;
    }
}
