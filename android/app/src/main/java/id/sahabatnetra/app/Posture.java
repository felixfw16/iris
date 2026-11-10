package id.sahabatnetra.app;

/**
 * How the back camera is held, from the rotation-vector sensor. Walking cues assume the phone
 * at chest height looking ahead; tilted towards the floor, the depth map's lower band is all
 * floor and read as an obstacle about a metre away, so the cue flipped between "lurus" and
 * "berhenti". This classifies the tilt so walking mode can hold steady instead.
 */
public final class Posture {
    /** Looking ahead (normal), tilted down (depth band unreliable), or facing the floor. */
    public static final int LEVEL = 0, TILTED = 1, FLOOR = 2;
    static final double TILTED_BELOW = -25, FLOOR_BELOW = -55;
    /** A depth map is reused only while the camera stays within this many degrees of its tilt. */
    static final double SAME_TILT = 15;

    private Posture() {}

    /**
     * Elevation of the back camera's view in degrees: 0 looking at the horizon, -90 straight at
     * the floor, +90 at the ceiling. [rotation] is the 3x3 row-major device-to-world matrix from
     * SensorManager.getRotationMatrixFromVector (world Z points up; the back camera looks along -Z).
     */
    public static double elevation(float[] rotation) {
        double up = -rotation[8];
        return Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, up))));
    }

    public static int classify(double elevation) {
        if (Double.isNaN(elevation)) return LEVEL; // no sensor: keep the previous behaviour
        if (elevation <= FLOOR_BELOW) return FLOOR;
        if (elevation <= TILTED_BELOW) return TILTED;
        return LEVEL;
    }

    /** True when a depth map captured at [then] still describes the view at [now]. */
    public static boolean sameTilt(double then, double now) {
        if (Double.isNaN(then) || Double.isNaN(now)) return true;
        return Math.abs(then - now) <= SAME_TILT && classify(then) == LEVEL;
    }
}
