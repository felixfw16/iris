import id.sahabatnetra.app.AssistantToolRouter;

public final class AssistantToolRouterCheck {
    private static int count = 0;
    private static void check(String question, String expected) {
        count++;
        String actual = AssistantToolRouter.route(question);
        if (!java.util.Objects.equals(expected, actual))
            throw new AssertionError(question + " -> " + actual + " (expected " + expected + ")");
    }
    public static void main(String[] args) {
        // Original scenarios.
        check("Di depan saya ada apa?", "detect_objects");
        check("Didepan ada apa", "detect_objects");
        check("Bacakan tulisan di depan saya", "read_text");
        check("Baca ini", "read_text");
        check("Bacakan cerita pendek", null);
        check("Berapa satu tambah satu?", null);
        // Scene phrasings that previously fell through to the slow LLM path.
        check("Ini apa?", "detect_objects");
        check("Apa yang ada di hadapan saya?", "detect_objects");
        check("Ada orang di sini?", "detect_objects");
        check("Berapa orang di ruangan ini?", "detect_objects");
        check("Coba lihatkan sekelilingku", "detect_objects");
        check("Kamu bisa melihat apa?", "detect_objects");
        check("Depan saya ada halangan tidak?", "detect_objects");
        // Reading phrasings.
        check("Bacakan papan ini", "read_text");
        check("Tolong bacain label itu", "read_text");
        check("Baca menu", "read_text");
        check("Apa yang tertulis di sini?", "read_text");
        // General questions must still go to the model.
        check("Apakah ada libur besok?", null);
        check("Siapa presiden pertama Indonesia?", null);
        check("Ceritakan tentang Bandung", null);
        check("Bacakan doa sebelum makan", null);
        System.out.println("AssistantToolRouter: " + count + " scenarios passed");
    }
}
