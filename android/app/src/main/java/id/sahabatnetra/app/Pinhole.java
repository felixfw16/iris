package id.sahabatnetra.app;

import java.util.HashMap;
import java.util.Map;

/**
 * Instant distance from a detector box with the pinhole model: distance = real height x focal
 * length / box height in pixels. Only for classes with a typical height, and only when the box
 * is not cut off by the frame edge (then its pixel height is not the object's). Expect roughly
 * 20-30% error; TIPSv2 corrects it when a fresh depth map is available.
 */
public final class Pinhole {
    // Typical heights in metres, by Indonesian label from the Open Images detector.
    private static final Map<String, Double> HEIGHT = new HashMap<>();
    static {
        HEIGHT.put("orang", 1.65); HEIGHT.put("pintu", 2.0); HEIGHT.put("kursi", .9); HEIGHT.put("bangku", .45);
        HEIGHT.put("bangku kecil", .45); HEIGHT.put("sofa", .85); HEIGHT.put("meja", .75); HEIGHT.put("meja makan", .75);
        HEIGHT.put("meja kerja", .75); HEIGHT.put("meja kecil", .45); HEIGHT.put("tempat tidur", .55); HEIGHT.put("lemari", 1.8);
        HEIGHT.put("rak", 1.5); HEIGHT.put("toilet", .8); HEIGHT.put("wastafel", .85); HEIGHT.put("mobil", 1.5);
        HEIGHT.put("sepeda", 1.0); HEIGHT.put("sepeda motor", 1.1); HEIGHT.put("kursi roda", .95); HEIGHT.put("kulkas", 1.7);
        HEIGHT.put("pohon", 4.0);
    }

    private Pinhole() {}

    /**
     * @param top,bottom box edges in pixels of an upright frame [frameHeight] tall
     * @param focal      focal length in pixels (square pixels: (width / 2) / tan(horizontal FOV / 2))
     * @return metres, or null when the class has no typical height or the box touches the edge
     */
    public static Double distance(String label, double top, double bottom, int frameHeight, double focal) {
        Double real = HEIGHT.get(label);
        double pixels = bottom - top;
        if (real == null || pixels < 8) return null;
        // A box cut by the top or bottom edge is shorter than the object: no estimate.
        if (top <= frameHeight * .01 || bottom >= frameHeight * .99) return null;
        return real * focal / pixels;
    }

    /** Focal length in pixels for a frame [width] wide with the given horizontal field of view. */
    public static double focal(int width, double horizontalFovDegrees) {
        return width / 2.0 / Math.tan(Math.toRadians(horizontalFovDegrees / 2));
    }
}
