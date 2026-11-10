import id.sahabatnetra.app.Posture;

public final class PostureCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    /** Rotation matrix for a portrait phone pitched by [degrees] (0 upright, -90 lying screen up). */
    private static float[] pitched(double degrees) {
        double a = Math.toRadians(-degrees);
        // Device x stays world x; device y and z rotate about it.
        return new float[] {
            1, 0, 0,
            0, (float) Math.cos(a), (float) -Math.sin(a),
            0, (float) Math.sin(a), (float) Math.cos(a)};
    }
    public static void main(String[] args) {
        check(Math.abs(Posture.elevation(new float[] {1, 0, 0, 0, 0, -1, 0, 1, 0})) < 1e-6, "upright portrait looks at the horizon");
        check(Math.abs(Posture.elevation(new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1}) + 90) < 1e-6, "lying screen up looks at the floor");
        check(Posture.classify(-10) == Posture.LEVEL, "slightly down is fine");
        check(Posture.classify(-35) == Posture.TILTED, "tilted down");
        check(Posture.classify(-70) == Posture.FLOOR, "facing the floor");
        check(Posture.classify(Double.NaN) == Posture.LEVEL, "no sensor keeps behaviour");
        check(Posture.sameTilt(-5, -12), "small change keeps the depth map");
        check(!Posture.sameTilt(-5, -30), "large change drops it");
        check(!Posture.sameTilt(-40, -38), "a map taken while tilted is never reused");
        System.out.println("Posture: " + count + " checks passed");
    }
}
