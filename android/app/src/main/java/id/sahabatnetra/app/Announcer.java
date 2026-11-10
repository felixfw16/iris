package id.sahabatnetra.app;

/**
 * When walking mode speaks. Per-frame cues (every 0.4 s) were a stream of speech; instead IRIS
 * announces the situation once, then again only after the walker has moved about 2 m or turned,
 * the way a sighted guide would. Getting worse (pelan, berhenti, a hazard) is spoken at once.
 * Position and heading come from the ARCore camera pose; without them (TIPSv2 fallback) the
 * situation is repeated every few seconds instead.
 */
public final class Announcer {
    static final double STEP_METERS = 2.0;
    static final double TURN_DEGREES = 35;
    static final long STOP_REPEAT_MS = 4000, IDLE_REPEAT_MS = 20000, NO_POSE_REPEAT_MS = 5000;

    private boolean started;
    private boolean measured; // the last announcement had a distance (not "belum terbaca")
    private int level;
    private String hazard = "";
    private double x = Double.NaN, z = Double.NaN, heading = Double.NaN;
    private long at;
    private int calmer; // frames in a row at a lower level than the last announcement

    /**
     * @param level   PathGuide level of this frame
     * @param hazard  key of a hazard in view ("" when none), e.g. "tangga"
     * @param ready   this frame has a distance (ARCore warms up for a few seconds first)
     * @param x,z     camera position on the floor plane in metres (NaN without ARCore)
     * @param heading camera heading in degrees (NaN without ARCore)
     * @return true when this frame's cue should be spoken
     */
    public boolean decide(int level, String hazard, boolean ready, double x, double z, double heading, long now) {
        boolean announce;
        if (!started) announce = true;
        // The first real distance after "Jarak belum terbaca" is news, even standing still.
        else if (ready && !measured) announce = true;
        else if (!hazard.isEmpty() && !hazard.equals(this.hazard)) announce = true;
        else if (level > this.level) announce = true;
        else if (level == PathGuide.STOP) announce = now - at >= STOP_REPEAT_MS;
        else if (level < this.level) announce = ++calmer >= 2;
        else if (Double.isNaN(x) || Double.isNaN(this.x)) announce = now - at >= NO_POSE_REPEAT_MS;
        else {
            double moved = Math.hypot(x - this.x, z - this.z);
            double turned = Math.abs(((heading - this.heading) % 360 + 540) % 360 - 180);
            announce = moved >= STEP_METERS || turned >= TURN_DEGREES || now - at >= IDLE_REPEAT_MS;
        }
        if (level >= this.level) calmer = 0;
        if (announce) {
            started = true; measured = ready; this.level = level; this.hazard = hazard;
            this.x = x; this.z = z; this.heading = heading; at = now; calmer = 0;
        }
        return announce;
    }

    public void reset() { started = false; measured = false; level = 0; hazard = ""; x = z = heading = Double.NaN; at = 0; calmer = 0; }
}
