import id.sahabatnetra.app.Announcer;
import id.sahabatnetra.app.PathGuide;

public final class AnnouncerCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Announcer a = new Announcer();
        int clear = PathGuide.CLEAR, caution = PathGuide.CAUTION, stop = PathGuide.STOP;
        // Standing up: the first cue is spoken.
        check(a.decide(clear, "", true, 0, 0, 0, 0), "first cue");
        // Walking straight: silent until 2 m.
        check(!a.decide(clear, "", true, 0, -0.8, 0, 400), "0.8 m: quiet");
        check(!a.decide(clear, "", true, 0, -1.9, 2, 1600), "1.9 m: quiet");
        check(a.decide(clear, "", true, 0, -2.1, 2, 2000), "2.1 m: speak");
        // Turning 40 degrees on the spot is a new view.
        check(!a.decide(clear, "", true, 0, -2.1, 20, 2400), "20 degrees: quiet");
        check(a.decide(clear, "", true, 0, -2.1, 42, 2800), "42 degrees: speak");
        // Getting worse is spoken at once, without waiting for 2 m.
        check(a.decide(caution, "", true, 0, -2.3, 42, 3200), "pelan at once");
        check(a.decide(stop, "", true, 0, -2.4, 42, 3600), "berhenti at once");
        check(!a.decide(stop, "", true, 0, -2.4, 42, 5000), "stop repeats after 4 s, not before");
        check(a.decide(stop, "", true, 0, -2.4, 42, 7700), "stop repeated");
        // Better again needs two frames, so one flicker does not say "lurus".
        check(!a.decide(clear, "", true, 1, -2.4, 42, 8100), "one clear frame: quiet");
        check(a.decide(clear, "", true, 1, -2.4, 42, 8500), "two clear frames: speak");
        // A hazard in view is spoken once.
        check(a.decide(clear, "tangga", true, 1, -2.5, 42, 8900), "hazard");
        check(!a.decide(clear, "tangga", true, 1, -2.6, 42, 9300), "same hazard: quiet");
        // Standing still: repeated every 20 s only.
        check(!a.decide(clear, "tangga", true, 1, -2.6, 42, 20000), "idle: quiet");
        check(a.decide(clear, "tangga", true, 1, -2.6, 42, 29400), "idle: 20 s repeat");
        // Without ARCore (no pose) the cue repeats every 5 s.
        Announcer b = new Announcer();
        check(b.decide(clear, "", true, Double.NaN, Double.NaN, Double.NaN, 0), "first");
        check(!b.decide(clear, "", true, Double.NaN, Double.NaN, Double.NaN, 3000), "3 s quiet");
        check(b.decide(clear, "", true, Double.NaN, Double.NaN, Double.NaN, 5100), "5 s repeat");
        // ARCore warming up: "belum terbaca" first, then the first real distance is announced at once.
        Announcer c = new Announcer();
        check(c.decide(clear, "", false, 0, 0, 0, 0), "warming up announced");
        check(!c.decide(clear, "", false, 0, 0, 0, 1000), "still warming: quiet");
        check(c.decide(clear, "", true, 0, 0, 0, 8000), "first distance: speak");
        check(!c.decide(clear, "", true, 0, -0.5, 0, 8400), "then quiet until 2 m");
        System.out.println("Announcer: " + count + " checks passed");
    }
}
