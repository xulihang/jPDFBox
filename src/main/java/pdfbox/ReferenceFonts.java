package pdfbox;

import java.util.Locale;

/**
 * Suggests a reference font file name from the name of a font embedded in a
 * PDF. Used by the repair report so that the caller knows which font file to
 * look for before calling {@link GarbledTextFixer}.
 *
 * <p>Chinese typesetting programs (Founder BookMaker) usually embed a subset
 * whose PostScript name still carries the original family or product code, so
 * the hint is derived from that name.</p>
 */
public final class ReferenceFonts {

    private ReferenceFonts() {
    }

    /**
     * @param baseFont a font name, with or without the six letter subset prefix
     * @return a file or family name such as {@code FZSSJW.TTF}, or null when
     *         nothing can be suggested
     */
    public static String suggest(String baseFont) {
        if (baseFont == null || baseFont.isEmpty()) {
            return null;
        }
        String name = baseFont.replaceFirst("^[A-Z]{6}\\+", "");
        String lower = name.toLowerCase(Locale.ROOT);
        String upper = name.toUpperCase(Locale.ROOT);

        // Founder BookMaker: every style name contains "BookMaker",
        // the style itself is lost, but FZSSJW (ShuSong) is the usual body font.
        if (lower.contains("bookmaker")) {
            return "FZSSJW.TTF";
        }
        // Founder fonts keep their product code in the PostScript name and the file
        // is named after it: FZSSJW.TTF = ShuSong, FZFSB.TTF = FangSong,
        // FZHTJW.TTF = HeiTi, FZKTJW.TTF = KaiTi, FZBSJW.TTF = BaoSong ...
        if (upper.matches("FZ[A-Z]{4}.*")) {
            return upper.substring(0, 6) + ".TTF";
        }
        if (lower.startsWith("stzhongsong")) {
            return "STZHONGS.TTF";
        }
        if (lower.startsWith("stxingkai")) {
            return "STXINGKA.TTF";
        }
        if (lower.startsWith("stkaiti")) {
            return "STKAITI.TTF";
        }
        if (lower.startsWith("stxihei")) {
            return "STXIHEI.TTF";
        }
        if (lower.startsWith("stsong")) {
            return "STSONG.TTF";
        }
        if (lower.startsWith("simsun")) {
            return "simsun.ttc";
        }
        if (lower.startsWith("simhei")) {
            return "simhei.ttf";
        }
        if (lower.startsWith("simkai")) {
            return "simkai.ttf";
        }
        if (lower.startsWith("simfang")) {
            return "simfang.ttf";
        }
        if (lower.startsWith("msyh") || lower.contains("yahei")) {
            return "msyh.ttc";
        }
        if (lower.startsWith("fzshusong") || lower.contains("shusong")) {
            return "FZSSJW.TTF";
        }
        if (lower.contains("fangsong")) {
            return "FZFSB.TTF or simfang.ttf";
        }
        if (lower.contains("heiti")) {
            return "FZHTJW.TTF or simhei.ttf";
        }
        if (lower.contains("kaiti")) {
            return "FZKTJW.TTF or simkai.ttf";
        }
        if (lower.contains("songti") || lower.endsWith("song")) {
            return "FZSSJW.TTF or simsun.ttc";
        }
        return null;
    }
}
