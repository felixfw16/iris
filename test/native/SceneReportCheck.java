import id.sahabatnetra.app.PathGuide;
import id.sahabatnetra.app.SceneReport;
import id.sahabatnetra.app.SceneReport.Item;
import java.util.Arrays;
import java.util.List;

public final class SceneReportCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    private static float[] scene(double... sectors) {
        float[] depth = new float[100 * 100];
        Arrays.fill(depth, 6f);
        for (int y = 40; y < 90; y++) for (int x = 0; x < 100; x++) depth[y * 100 + x] = (float) sectors[x * 5 / 100];
        return depth;
    }
    public static void main(String[] args) {
        // Empty seat: the chair with a person on it is taken, the other one is free.
        List<Item> room = Arrays.asList(
            Item.of("kursi", .05, .5, .30, .9, 1.8),
            Item.of("kursi", .60, .5, .85, .9, 2.5),
            Item.of("orang", .58, .2, .88, .85, 2.4));
        String seats = SceneReport.emptySeats(room, 66);
        check(seats.startsWith("Ada satu tempat duduk kosong: kursi, 1,8 meter,") && seats.contains("ke kiri"), seats);
        check(SceneReport.emptySeats(Arrays.asList(Item.of("orang", 0, 0, 1, 1, 2.0)), 66).startsWith("Belum terlihat kursi"), "no seat");
        check(SceneReport.emptySeats(Arrays.asList(Item.of("kursi", .4, .5, .6, .9, 2.0), Item.of("orang", .4, .3, .6, .8, 2.0)), 66)
            .equals("Tempat duduk yang terlihat sedang dipakai."), "all taken");

        // Walking: the blocker in the centre is named, hazards come first.
        PathGuide.Cue stop = PathGuide.cue(scene(3, 3, .7, 3, 3), 100);
        String cue = SceneReport.walkCue(stop, Arrays.asList(Item.of("kursi", .40, .5, .62, .95, .7)), 66);
        check(cue.equals("Berhenti, kursi 0,7 meter. Lega di kiri."), cue);
        cue = SceneReport.walkCue(PathGuide.cue(scene(4, 4, 4, 4, 4), 100), Arrays.asList(Item.of("tangga", .3, .4, .7, 1, 2.0)), 66);
        check(cue.startsWith("Awas, tangga, 2,0 meter, lurus di depan.") && cue.endsWith("Lurus, halangan 4,0 meter."), cue);
        // A clear path is not renamed after a far object.
        cue = SceneReport.walkCue(PathGuide.cue(scene(4, 4, 4, 4, 4), 100), Arrays.asList(Item.of("meja", .4, .4, .6, .9, 3.5)), 66);
        check(cue.equals("Lurus, halangan 4,0 meter."), cue);

        List<String> marks = SceneReport.landmarks(Arrays.asList(Item.of("pintu", .7, .1, .9, .9, 2.1), Item.of("pintu", .1, .1, .2, .9, null)), 66);
        check(marks.size() == 1 && marks.get(0).startsWith("Pintu, 2,1 meter,") && marks.get(0).contains("ke kanan"), marks.toString());

        String hints = SceneReport.hints(room, 66);
        check(hints.contains("kursi (kosong) 1,8 meter") && hints.contains("kursi (dipakai) 2,5 meter") && hints.contains("orang 2,4 meter"), hints);
        // The room labelled "rumah" (seen on the tablet) and a box filling the view are not obstacles.
        List<Item> kept = SceneReport.relevant(Arrays.asList(Item.of("rumah", .1, .1, .5, .5, 1.1),
            Item.of("lemari", 0, 0, .9, .9, 1.0), Item.of("kursi", .4, .5, .6, .9, 1.8)));
        check(kept.size() == 1 && kept.get(0).label.equals("kursi"), kept.size() + " kept");
        // Spoken walking cues: short, and keyed without names or numbers.
        String[] said = SceneReport.speech(stop, Arrays.asList(Item.of("kursi", .40, .5, .62, .95, .7)));
        check(said[1].equals("Berhenti, kursi. Ke kiri.") && said[0].equals("berhenti kiri"), said[1]);
        String[] other = SceneReport.speech(PathGuide.cue(scene(3, 3, .6, 3, 3), 100), Arrays.asList(Item.of("meja", .40, .5, .62, .95, .6)));
        check(other[0].equals(said[0]), "same state, different object and distance: same key");
        String[] caution = SceneReport.speech(PathGuide.cue(scene(3, 3, 1.4, 3, 3), 100), new java.util.ArrayList<>());
        check(caution[1].startsWith("Pelan, 1,5 meter."), caution[1]);
        check(SceneReport.speech(PathGuide.cue(scene(4, 4, 4, 4, 4), 100), new java.util.ArrayList<>())[1].equals("Lurus."), "clear");
        check(SceneReport.speech(stop, Arrays.asList(Item.of("tangga", .3, .4, .7, 1, 2.0)))[1].equals("Awas, tangga."), "hazard first");
        System.out.println("SceneReport: " + count + " checks passed");
    }
}
