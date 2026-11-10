package id.sahabatnetra.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic safety path (no LLM), modelled on Vision Assist: detector boxes plus measured
 * depth become instant spoken alerts, landmarks and empty seats. Gemma only gets these as hints.
 */
public final class SceneReport {
    /** One detection; box is normalized 0..1 in the upright frame, [meters] may be null. */
    public static final class Item {
        public final String label;
        public final double left, top, right, bottom;
        public final Double meters;
        Item(String label, double left, double top, double right, double bottom, Double meters) {
            this.label = label; this.left = left; this.top = top; this.right = right; this.bottom = bottom; this.meters = meters;
        }
        public static Item of(String label, double left, double top, double right, double bottom, Double meters) {
            return new Item(label, left, top, right, bottom, meters);
        }
        double centerX() { return (left + right) / 2; }
        double area() { return Math.max(0, right - left) * Math.max(0, bottom - top); }
    }

    // Glass is invisible to depth; mirrors and windows are the detector's closest signal for it.
    private static final Set<String> HAZARDS = new HashSet<>(Arrays.asList("tangga", "cermin", "jendela", "kursi roda", "sepeda", "sepeda motor", "mobil"));
    private static final Set<String> LANDMARKS = new HashSet<>(Arrays.asList("pintu", "orang", "toilet", "wastafel", "tempat tidur", "meja", "meja makan", "meja kerja", "sofa", "kursi", "bangku"));
    private static final Set<String> SEATS = new HashSet<>(Arrays.asList("kursi", "sofa", "bangku", "bangku kecil"));

    private SceneReport() {}

    static String where(Item item, double fov) {
        String direction = SpatialGuide.direction(SpatialGuide.bearing(item.centerX(), fov));
        return item.meters == null ? direction : SpatialGuide.meters(item.meters) + " meter, " + direction;
    }

    /** True when a person box covers at least 30% of the seat or its centre sits on the seat. */
    static boolean occupied(Item seat, List<Item> items) {
        for (Item other : items) {
            if (!other.label.equals("orang")) continue;
            double overlap = Math.max(0, Math.min(seat.right, other.right) - Math.max(seat.left, other.left))
                * Math.max(0, Math.min(seat.bottom, other.bottom) - Math.max(seat.top, other.top));
            double cx = other.centerX(), cy = (other.top + other.bottom) / 2;
            boolean centreOnSeat = cx >= seat.left && cx <= seat.right && cy >= seat.top - (seat.bottom - seat.top) && cy <= seat.bottom;
            if (overlap >= seat.area() * .3 || centreOnSeat) return true;
        }
        return false;
    }

    /** "Ada 2 kursi kosong: ..." or a clear statement that none is visible. */
    public static String emptySeats(List<Item> items, double fov) {
        List<String> free = new ArrayList<>();
        int taken = 0;
        List<Item> seats = new ArrayList<>();
        for (Item item : items) if (SEATS.contains(item.label)) seats.add(item);
        seats.sort((a, b) -> Double.compare(a.meters == null ? 99 : a.meters, b.meters == null ? 99 : b.meters));
        for (Item seat : seats) {
            if (occupied(seat, items)) taken++;
            else free.add(seat.label + ", " + where(seat, fov));
        }
        if (free.isEmpty()) return taken > 0 ? "Tempat duduk yang terlihat sedang dipakai." : "Belum terlihat kursi. Putar badan perlahan lalu tanya lagi.";
        String count = free.size() == 1 ? "Ada satu tempat duduk kosong: " : "Ada " + free.size() + " tempat duduk kosong: ";
        return count + String.join("; ", free) + ".";
    }

    /**
     * The walking cue: the path cue from depth, with the blocking object named when the
     * detector sees one in the centre, preceded by hazard warnings within 4 m.
     */
    // Whole-scene labels: indoors the detector called the room "rumah" and walking said
    // "Berhenti, rumah 1,1 meter". They describe the place, not an obstacle.
    private static final Set<String> SCENE = new HashSet<>(Arrays.asList("rumah", "bangunan", "gedung kantor", "gedung tinggi", "menara"));

    /** Objects worth naming while walking: no whole-scene labels, no box covering most of the view. */
    public static List<Item> relevant(List<Item> items) {
        List<Item> kept = new ArrayList<>();
        for (Item item : items) if (!SCENE.contains(item.label) && item.area() <= .5) kept.add(item);
        return kept;
    }

    public static String walkCue(PathGuide.Cue cue, List<Item> items, double fov) {
        List<String> warnings = new ArrayList<>();
        Item blocker = null;
        for (Item item : items) {
            if (HAZARDS.contains(item.label) && (item.meters == null || item.meters <= 4)) warnings.add("Awas, " + item.label + ", " + where(item, fov) + ".");
            boolean centre = item.right > .35 && item.left < .65;
            if (centre && item.meters != null && (blocker == null || item.meters < blocker.meters)) blocker = item;
        }
        String path = cue.text;
        if (cue.level != PathGuide.CLEAR && blocker != null && blocker.meters <= cue.meters[2] + .5) {
            // "Berhenti, halangan 1,0 meter." -> "Berhenti, kursi 1,0 meter."
            path = path.replaceFirst("halangan", blocker.label);
        }
        return (String.join(" ", warnings) + " " + path).trim();
    }

    /**
     * What to say aloud while walking, kept short so it ends before the situation changes.
     * [0] is a stable key (state and steering side, no names or numbers): speech repeats only
     * when the key changes, so "1,2 m" vs "1,3 m" or "kursi" vs "halangan" stays quiet.
     * [1] is the phrase. Continuous distance feedback is the beep, not the voice.
     */
    public static String[] speech(PathGuide.Cue cue, List<Item> items) {
        for (Item item : items) if (HAZARDS.contains(item.label) && item.meters != null && item.meters <= 3)
            return new String[] {"awas " + item.label, "Awas, " + item.label + "."};
        String side = cue.text.contains("kiri") ? "kiri" : cue.text.contains("kanan") ? "kanan" : "";
        Item blocker = null;
        for (Item item : items) {
            boolean centre = item.right > .35 && item.left < .65;
            if (centre && item.meters != null && item.meters <= cue.meters[2] + .5 && (blocker == null || item.meters < blocker.meters)) blocker = item;
        }
        if (cue.level == PathGuide.STOP) {
            String what = blocker == null ? "" : ", " + blocker.label;
            return new String[] {"berhenti " + side, "Berhenti" + what + "." + (side.isEmpty() ? "" : " Ke " + side + ".")};
        }
        if (cue.level == PathGuide.CAUTION) {
            // Half-metre steps: the phrase only changes when the distance really did.
            double ahead = Math.round(cue.meters[2] * 2) / 2.0;
            return new String[] {"pelan " + side, "Pelan, " + SpatialGuide.meters(ahead) + " meter." + (side.isEmpty() ? "" : " Geser " + side + ".")};
        }
        if (cue.meters[2] >= PathGuide.FAR) return new String[] {"belum", "Gerakkan pelan."};
        return new String[] {"lurus", "Lurus."};
    }

    /** Landmarks worth announcing once while walking, e.g. "Pintu, 2,1 meter, 20 derajat ke kanan." */
    public static List<String> landmarks(List<Item> items, double fov) {
        List<String> result = new ArrayList<>();
        for (Item item : items) if (LANDMARKS.contains(item.label) && item.meters != null && item.meters <= 5)
            result.add(item.label.substring(0, 1).toUpperCase(Locale.ROOT) + item.label.substring(1) + ", " + where(item, fov) + ".");
        return result;
    }

    /** Detector hints for Gemma's grounded answers, e.g. "kursi (kosong) 1,8 m, 20 derajat ke kiri". */
    public static String hints(List<Item> items, double fov) {
        List<String> parts = new ArrayList<>();
        for (Item item : items) {
            String state = SEATS.contains(item.label) ? (occupied(item, items) ? " (dipakai)" : " (kosong)") : "";
            parts.add(item.label + state + " " + where(item, fov));
        }
        return String.join("; ", parts);
    }
}
