package id.sahabatnetra.app;

import java.util.regex.Pattern;

/**
 * Fast path for explicit camera requests; other requests go to the model.
 * Every phrase matched here skips a full LLM generation (seconds on a phone CPU),
 * so common spoken variants are listed explicitly. Ambiguous general questions
 * (e.g. "apakah ada libur besok?") deliberately fall through to the model.
 */
public final class AssistantToolRouter {
    private static final String READABLE = "label|papan|menu|kertas|dokumen|surat|layar|struk|kemasan|bungkus|nota|resep|plang|buku|halaman|tulisan|teks";
    private static final Pattern TEXT = Pattern.compile("(?iu)"
        + "\\b(teks|tulisan|huruf)\\b"
        // "baca ini", "bacakan papan ini", "tolong bacain label itu"
        + "|\\b(baca|bacakan|bacain)\\s+(\\p{L}+\\s+)?(ini|itu)\\b"
        + "|\\b(baca|bacakan|bacain)\\s+(" + READABLE + ")\\b"
        + "|\\b(tertulis|bunyinya)\\b");
    private static final Pattern SCENE = Pattern.compile("(?iu)"
        + "di\\s*(depan|sekitar|sekeliling|hadapan)"
        + "|\\b(depan|sekitar|sekeliling)\\s+(saya|aku|ku|gue|gw)\\b"
        + "|\\bsekelilingku\\b|\\bsekitarku\\b"
        + "|\\bada\\s+apa\\b|\\bapa\\s+(ini|itu)\\b|\\b(ini|itu)\\s+apa\\b"
        + "|\\bada\\s+(orang|benda|barang|halangan|rintangan)\\b"
        + "|\\bberapa\\s+(orang|benda|barang)\\b"
        + "|\\b(me)?(lihat|liat)(kan|lah|in)?\\b|\\bkamera\\b|\\bterlihat\\b|\\bkelihatan\\b");

    private AssistantToolRouter() {}

    public static String route(String question) {
        if (question == null) return null;
        if (TEXT.matcher(question).find()) return "read_text";
        if (SCENE.matcher(question).find()) return "detect_objects";
        return null;
    }
}
