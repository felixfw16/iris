import id.sahabatnetra.app.SpatialGuide;

public final class SpatialGuideCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    private static void route(String question, String expected) {
        String actual = SpatialGuide.route(question);
        check(java.util.Objects.equals(expected, actual), question + " -> " + actual + " (expected " + expected + ")");
    }
    public static void main(String[] args) {
        // Scout: camera questions are measured, reading goes to OCR, the rest stays text-only.
        route("Di depan saya ada apa?", "spatial");
        route("Berapa jarak kursi itu?", "spatial");
        route("Seberapa jauh pintunya?", "spatial");
        route("Di mana mejanya?", "spatial");
        route("Apa yang paling dekat dengan saya?", "spatial");
        route("Ada halangan nggak?", "spatial");
        route("Bacakan tulisan ini", "read_text");
        route("Berapa satu tambah satu?", null);
        route("Ceritakan tentang Jakarta", null);
        route("Arahkan saya ke rumah sakit", null);

        // Bearing: centre is straight ahead, frame edges are half the field of view.
        check(Math.abs(SpatialGuide.bearing(.5, 66)) < 1e-9, "centre bearing");
        check(Math.abs(SpatialGuide.bearing(0, 66) + 33) < 1e-9, "left edge bearing");
        check(Math.abs(SpatialGuide.bearing(1, 66) - 33) < 1e-9, "right edge bearing");
        check(SpatialGuide.bearing(.25, 66) > -33 && SpatialGuide.bearing(.25, 66) < -16.5, "pinhole is not linear");
        check(SpatialGuide.direction(-3).equals("lurus di depan"), "straight");
        check(SpatialGuide.direction(-23).equals("25 derajat ke kiri"), SpatialGuide.direction(-23));
        check(SpatialGuide.direction(31).equals("30 derajat ke kanan"), SpatialGuide.direction(31));
        check(SpatialGuide.meters(1.84).equals("1,8"), SpatialGuide.meters(1.84));

        // Guard: only measured distances may be spoken.
        double[] measured = {1.8, 3.2};
        check(SpatialGuide.grounded("Kursi sekitar 1,8 meter, 25 derajat ke kiri.", measured), "comma decimal");
        check(SpatialGuide.grounded("Pintu 3.2 m di depan.", measured), "dot decimal");
        check(SpatialGuide.grounded("Ada kursi di kiri, jaraknya belum terukur.", measured), "no number");
        check(SpatialGuide.grounded("Kursi di arah jam 11, 1,8 meter.", measured), "clock is not a length");
        check(!SpatialGuide.grounded("Meja sekitar 2,5 meter.", measured), "invented distance");
        check(!SpatialGuide.grounded("Kursi sekitar 3 langkah.", measured), "steps never measured");
        check(!SpatialGuide.grounded("Kursi 180 cm di kiri.", measured), "centimetres never measured");
        check(!SpatialGuide.grounded("Ada orang 1 meter di depan.", new double[0]), "nothing measured");
        // Real Gemma 4 E2B replies captured on desktop (scripts/probe_gemma_guide.py).
        String split = "{\"objects\":[{\"id\":1,\"label\":\"mobil bus\",\"box_2d\":[215,14,685,985]},{\"id\":2,\"label\":\"pria\",\"box_2d\":[374,65,835,265]},"
            + "{\"id\":3,\"label\":\"pria\",\"box_2d\":[384,275,814,425]}]}\n{\"answer\":\"Di depan Anda terdapat sebuah mobil bus [1]. Di depannya terlihat beberapa orang pria [2, 3].\"}";
        java.util.List<SpatialGuide.Spot> spots = SpatialGuide.spots(split);
        check(spots.size() == 3 && spots.get(0).label.equals("mobil bus") && spots.get(1).box[1] == 65, "split JSON objects");
        String answer = SpatialGuide.answer(split);
        check(answer.startsWith("Di depan Anda terdapat sebuah mobil bus [1]"), answer);
        java.util.List<String> phrases = java.util.Arrays.asList("3,2 meter, lurus di depan", "1,8 meter, 20 derajat ke kiri", "2,0 meter, 10 derajat ke kiri");
        String spoken = SpatialGuide.compose(answer, spots, phrases);
        check(spoken.equals("Di depan Anda terdapat sebuah mobil bus, 3,2 meter, lurus di depan. Di depannya terlihat beberapa orang pria, "
            + "1,8 meter, 20 derajat ke kiri dan 2,0 meter, 10 derajat ke kiri."), spoken);
        check(SpatialGuide.grounded(spoken, new double[]{3.2, 1.8, 2.0}), "composed answer is grounded");

        // Answer outside the JSON and an id that points at the wrong object.
        String loose = "```json\n{\"objects\":[{\"id\":1,\"label\":\"pria\",\"box_2d\":[373,65,834,264]},{\"id\":2,\"label\":\"mobil bus\",\"box_2d\":[215,23,685,980]}]}\n```\n"
            + "Orang-orang terlihat di depan bus [1].";
        spots = SpatialGuide.spots(loose);
        answer = SpatialGuide.answer(loose);
        check(answer.equals("Orang-orang terlihat di depan bus [1]."), answer);
        spoken = SpatialGuide.compose(answer, spots, java.util.Arrays.asList("1,8 meter, 20 derajat ke kiri", "3,2 meter, lurus di depan"));
        // Gemma answered, so no position list is appended (the user asked for plain answers).
        check(spoken.equals("Orang-orang terlihat di depan bus."), spoken);
        spoken = SpatialGuide.compose("", spots, java.util.Arrays.asList("1,8 meter, 20 derajat ke kiri", "3,2 meter, lurus di depan"));
        check(spoken.equals("Pria, 1,8 meter, 20 derajat ke kiri; mobil bus, 3,2 meter, lurus di depan."), spoken);
        check(SpatialGuide.friendly(2.2, -20).equals("agak ke kiri, sekitar 2 meter"), SpatialGuide.friendly(2.2, -20));
        check(SpatialGuide.friendly(1.3, 5).equals("di depan, sekitar 1,5 meter"), SpatialGuide.friendly(1.3, 5));
        check(SpatialGuide.friendly(null, 40).equals("di kanan"), SpatialGuide.friendly(null, 40));

        // Prose prefixed with "answer>" (seen on the tablet).
        answer = SpatialGuide.answer("{\"objects\":[]}\nanswer>Di depan Anda ada laptop [1].");
        check(answer.equals("Di depan Anda ada laptop [1]."), answer);

        // Unclosed JSON (seen on the tablet) must not leave "]" to be read aloud.
        answer = SpatialGuide.answer("```json\n{\"objects\":[{\"id\":1,\"label\":\"meja\",\"box_2d\": [390, 130, 785, 563]}]\n```\nMeja [1] terlihat.");
        check(answer.equals("Meja [1] terlihat."), answer);

        // Hazards come first with "Awas", whether or not the answer placed them.
        String risky = "{\"objects\":[{\"id\":1,\"label\":\"pintu kaca\",\"box_2d\":[100,300,900,700],\"bahaya\":true},"
            + "{\"id\":2,\"label\":\"kursi\",\"box_2d\":[500,0,900,200],\"bahaya\":false}],\"answer\":\"Ada pintu kaca [1] dan kursi [2].\"}";
        spots = SpatialGuide.spots(risky);
        check(spots.get(0).hazard && !spots.get(1).hazard, "hazard flags");
        spoken = SpatialGuide.compose(SpatialGuide.answer(risky), spots, java.util.Arrays.asList("1,5 meter, lurus di depan", "1,0 meter, 25 derajat ke kiri"));
        check(spoken.equals("Awas, pintu kaca, 1,5 meter, lurus di depan. Ada pintu kaca, 1,5 meter, lurus di depan, dan kursi, 1,0 meter, 25 derajat ke kiri."), spoken);

        // Objects without a box are ignored; nothing to place leaves the answer unchanged.
        check(SpatialGuide.spots("{\"objects\":[{\"id\":1,\"label\":\"laptop\"}]}").isEmpty(), "box missing");
        check(SpatialGuide.compose("Tidak terlihat ada kursi.", new java.util.ArrayList<>(), new java.util.ArrayList<>()).equals("Tidak terlihat ada kursi."), "no spots");
        System.out.println("SpatialGuide: " + count + " checks passed");
    }
}
