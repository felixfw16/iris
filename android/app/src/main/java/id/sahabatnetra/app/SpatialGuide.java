package id.sahabatnetra.app;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic parts of the Gemma spatial guide (the "Scout" and the answer guard), kept
 * free of Android types so they can be checked on a desktop JVM.
 * Distances and bearings always come from YOLO + depth; Gemma only phrases them.
 */
public final class SpatialGuide {
    private static final Pattern SPATIAL = Pattern.compile("(?iu)"
        + "\\bjarak(nya)?\\b|\\bberapa\\s+(meter|jauh|dekat)\\b|\\bseberapa\\s+(jauh|dekat)\\b"
        + "|\\b(di\\s*mana|dimana|letak(nya)?|posisi(nya)?|arah(nya)?)\\b"
        + "|\\b(me)?nabrak\\b|\\bterhalang\\b|\\b(halangan|rintangan)\\b"
        + "|\\b(paling|yang)\\s+dekat\\b|\\bjalan(an)?\\s+(di\\s*depan|kosong|aman)\\b");
    // A number followed by a length unit, e.g. "1,8 meter", "2 m", "50 cm", "3 langkah".
    private static final Pattern LENGTH = Pattern.compile("(?iu)(\\d+(?:[.,]\\d+)?)\\s*(meter|m|cm|sentimeter|langkah)\\b");

    private SpatialGuide() {}

    /** "read_text", "spatial" or null (general question, no camera needed). */
    public static String route(String question) {
        String tool = AssistantToolRouter.route(question);
        if ("read_text".equals(tool)) return tool;
        if ("detect_objects".equals(tool) || (question != null && SPATIAL.matcher(question).find())) return "spatial";
        return null;
    }

    /** Horizontal angle in degrees (negative = left) for a box centre in [0, 1] of the frame width. */
    public static double bearing(double centerX, double horizontalFovDegrees) {
        double half = Math.toRadians(horizontalFovDegrees / 2);
        return Math.toDegrees(Math.atan((centerX - .5) * 2 * Math.tan(half)));
    }

    /** Spoken direction, rounded to 5 degrees so the TTS output stays short. */
    public static String direction(double degrees) {
        long rounded = Math.round(Math.abs(degrees) / 5) * 5;
        if (rounded < 10) return "lurus di depan";
        return rounded + " derajat ke " + (degrees < 0 ? "kiri" : "kanan");
    }

    // "[1]" or "[2, 3]" markers written by Gemma after an object name.
    private static final Pattern MARKER_LIST = Pattern.compile("\\s*\\[(\\d+(?:\\s*,\\s*\\d+)*)\\]");

    // One object anywhere in Gemma's reply that carries a box, e.g. {"id":1,"label":"kursi","box_2d":[1,2,3,4]}.
    private static final Pattern SPOT = Pattern.compile("\\{[^{}]*?\"box_2d\"\\s*:\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\][^{}]*\\}");
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*(\\d+)");
    private static final Pattern LABEL = Pattern.compile("\"label\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern HAZARD = Pattern.compile("\"bahaya\"\\s*:\\s*true");
    private static final Pattern ANSWER =Pattern.compile("\"answer\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** An object Gemma localized; [box] is [ymin, xmin, ymax, xmax] normalized to 0-1000. */
    public static final class Spot {
        public final int id;
        public final String label;
        public final int[] box;
        /** Gemma marked it as a hazard for a blind walker (glass, stairs, wet floor, ...). */
        public final boolean hazard;
        Spot(int id, String label, int[] box, boolean hazard) { this.id = id; this.label = label; this.box = box; this.hazard = hazard; }
    }

    /**
     * Objects with a box, wherever they appear: the small model sometimes splits its JSON in
     * two or closes it early, so the reply is scanned instead of parsed as one document.
     */
    public static java.util.List<Spot> spots(String raw) {
        java.util.List<Spot> result = new java.util.ArrayList<>();
        Matcher matcher = SPOT.matcher(raw);
        while (matcher.find() && result.size() < 8) {
            int[] box = new int[4];
            for (int i = 0; i < 4; i++) box[i] = Math.min(1000, Integer.parseInt(matcher.group(i + 1)));
            if (box[2] <= box[0] || box[3] <= box[1]) continue;
            Matcher id = ID.matcher(matcher.group());
            Matcher label = LABEL.matcher(matcher.group());
            result.add(new Spot(id.find() ? Integer.parseInt(id.group(1)) : result.size() + 1,
                label.find() ? label.group(1) : "benda", box, HAZARD.matcher(matcher.group()).find()));
        }
        return result;
    }

    /** The "answer" field, or the prose left after removing JSON and code fences. */
    public static String answer(String raw) {
        Matcher matcher = ANSWER.matcher(raw);
        if (matcher.find()) return matcher.group(1).replace("\\\"", "\"").replace("\\n", " ").trim();
        // Seen on device: the prose after the JSON started with "answer>" or "answer:".
        return raw.replaceAll("(?s)\\{.*\\}", " ").replaceAll("```(json)?", " ").replaceAll("[*#`\"{}]", " ")
            // An unclosed JSON array leaves a stray "]" or "," before the prose (seen on device).
            .replaceAll("^[\\s\\[\\],:;]+", "")
            .replaceAll("(?i)^\\s*(answer|jawaban)\\s*[:>=-]*\\s*", "").replaceAll("\\s{2,}", " ").trim();
    }

    /**
     * Replaces [id] markers with the measured phrase of that object, but only when the
     * object's name appears just before the marker (the small model sometimes mixes up ids).
     * Objects that were not placed this way are listed after the answer with their own label.
     */
    public static String compose(String answer, java.util.List<Spot> spots, java.util.List<String> phrases) {
        boolean[] used = new boolean[spots.size()];
        Matcher matcher = MARKER_LIST.matcher(answer);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String before = answer.substring(Math.max(0, matcher.start() - 40), matcher.start()).toLowerCase(Locale.ROOT);
            java.util.List<String> placed = new java.util.ArrayList<>();
            for (String part : matcher.group(1).split(",")) {
                int id = Integer.parseInt(part.trim());
                for (int i = 0; i < spots.size(); i++) {
                    String name = spots.get(i).label.toLowerCase(Locale.ROOT).split("\\s+")[0];
                    if (spots.get(i).id == id && !used[i] && before.contains(name)) { placed.add(phrases.get(i)); used[i] = true; break; }
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(placed.isEmpty() ? "" : ", " + String.join(" dan ", placed) + ","));
        }
        matcher.appendTail(out);
        String text = out.toString()
            .replaceAll(",\\s*,", ",")
            .replaceAll(",\\s*([.!?;:])", "$1")
            .replaceAll(",\\s*$", "")
            .replaceAll("\\s{2,}", " ")
            .trim();
        // Hazards are spoken first, with "Awas", even when the answer already named them.
        java.util.List<String> warnings = new java.util.ArrayList<>();
        java.util.List<String> rest = new java.util.ArrayList<>();
        for (int i = 0; i < spots.size(); i++) {
            if (spots.get(i).hazard) warnings.add("Awas, " + spots.get(i).label + ", " + phrases.get(i) + ".");
            else if (!used[i] && rest.size() < 4) rest.add(spots.get(i).label + ", " + phrases.get(i));
        }
        if (!text.isEmpty() && !text.matches("(?s).*[.!?]$")) text += ".";
        // Gemma's own answer is enough; a list of every position only when it gave no answer.
        boolean list = text.isEmpty() && !rest.isEmpty();
        String spoken = String.join(" ", warnings) + " " + text + (list ? " " + capitalize(String.join("; ", rest)) + "." : "");
        return spoken.replaceAll("\\s{2,}", " ").trim();
    }

    /**
     * Plain spoken position for Gemma's answers, e.g. "agak ke kiri, sekitar 2 meter": words
     * instead of degrees and half-metre steps, which a walker can use.
     */
    public static String friendly(Double meters, double degrees) {
        double angle = Math.abs(degrees);
        String side = angle < 12 ? "di depan" : (angle < 35 ? "agak ke " : "di ") + (degrees < 0 ? "kiri" : "kanan");
        if (meters == null) return side;
        return side + ", sekitar " + meters(halfMeter(meters)).replace(",0", "") + " meter";
    }

    /** Rounded to 0.5 m, at least 0.5 m; the value [friendly] speaks. */
    public static double halfMeter(double meters) { return Math.max(.5, Math.round(meters * 2) / 2.0); }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    public static String meters(double value) {
        return String.format(Locale.ROOT, "%.1f", value).replace('.', ',');
    }

    /**
     * True when every length in [answer] matches a measured distance (±0.15 m, as Gemma
     * may round to one decimal). Steps and centimetres are never measured, so they fail.
     */
    public static boolean grounded(String answer, double[] measured) {
        Matcher matcher = LENGTH.matcher(answer);
        while (matcher.find()) {
            String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            if (!unit.equals("meter") && !unit.equals("m")) return false;
            double value = Double.parseDouble(matcher.group(1).replace(',', '.'));
            boolean found = false;
            for (double reading : measured) if (Math.abs(reading - value) <= .15) { found = true; break; }
            if (!found) return false;
        }
        return true;
    }
}
