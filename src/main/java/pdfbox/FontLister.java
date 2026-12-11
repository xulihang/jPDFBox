package pdfbox;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;

/**
 * Lists the fonts used by a PDF and suggests, for the ones that copy as
 * garbage, which reference font to pass to {@link GarbledTextFixer}.
 *
 * <p>Fonts without a usable Unicode mapping copy as garbage; their glyphs are
 * identified by comparing their shapes with a reference font.  A document made
 * by a Chinese typesetting program is usually best repaired with a font of the
 * same family, so the embedded font names are reported together with a hint
 * such as {@code FZSSJW.TTF} for the Founder BookMaker {@code FzBookMaker} subsets.</p>
 *
 * <pre>
 * PDFBoxWrapper wrapper = new PDFBoxWrapper();
 * wrapper.Initialize("input.pdf");
 * System.out.println(wrapper.GetFontReport());
 * </pre>
 */
public final class FontLister {

    private FontLister() {
    }

    /** One font of the document. */
    public static final class Entry {
        private final String name;
        private final String baseFont;
        private final String fontKey;
        private final int usedCodes;
        private final int mappedCodes;
        private final int lowConfidence;
        private final boolean garbled;
        private final boolean repaired;
        private final String referenceHint;

        Entry(GarbledTextFixer.FontStat stat) {
            this.baseFont = stat.getBaseFont();
            this.name = stat.getBaseFont().replaceFirst("^[A-Z]{6}\\+", "");
            this.fontKey = stat.getFontKey();
            this.usedCodes = stat.getUsedCodes();
            this.mappedCodes = stat.getMappedCodes();
            this.lowConfidence = stat.getLowConfidence();
            this.garbled = stat.isGarbled();
            this.repaired = stat.isRepaired();
            this.referenceHint = ReferenceFonts.suggest(stat.getBaseFont());
        }

        /** Font name without the six-letter subset prefix, e.g. "FzBookMaker2DlFont2". */
        public String getName() {
            return name;
        }

        /** Name as it appears in the PDF, usually with a subset prefix. */
        public String getBaseFont() {
            return baseFont;
        }

        /** Stable key used by the repair report and by manual overrides. */
        public String getFontKey() {
            return fontKey;
        }

        /** Distinct character codes the font uses for text. */
        public int getUsedCodes() {
            return usedCodes;
        }

        /** Codes that were given a Unicode mapping. */
        public int getMappedCodes() {
            return mappedCodes;
        }

        /** Mappings the fixer was not confident about. */
        public int getLowConfidence() {
            return lowConfidence;
        }

        /** True when the font has codes without a usable Unicode mapping. */
        public boolean isGarbled() {
            return garbled;
        }

        public boolean isRepaired() {
            return repaired;
        }

        /**
         * A font file or family to try as reference font for this font, e.g.
         * {@code FZSSJW.TTF} for a FzBookMaker subset, or null when unknown.
         */
        public String getReferenceFontHint() {
            return referenceHint;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(name);
            if (usedCodes > 0) {
                sb.append("  codes=").append(usedCodes).append(" mapped=").append(mappedCodes);
                if (garbled) {
                    sb.append(garbled ? "  GARBLED" : "");
                }
            } else {
                sb.append("  (no text)");
            }
            if (referenceHint != null) {
                sb.append("  reference font: ").append(referenceHint);
            }
            return sb.toString();
        }
    }

    /** All fonts of the document, one per font object, in document order. */
    public static List<Entry> list(PDDocument document) throws IOException {
        // The fixer already walks pages, form XObjects and inherited resources
        // and records how many codes of each font are mapped.
        GarbledTextFixer.Result result = GarbledTextFixer.scan(document);
        List<Entry> out = new ArrayList<Entry>();
        for (GarbledTextFixer.FontStat stat : result.getFonts()) {
            out.add(new Entry(stat));
        }
        return out;
    }

    /**
     * A text report grouped by font name: one line per distinct font with the
     * number of font objects, used and mapped codes and the reference font hint.
     */
    public static String report(PDDocument document) throws IOException {
        List<Entry> entries = list(document);
        Map<String, List<Entry>> groups = new LinkedHashMap<String, List<Entry>>();
        for (Entry e : entries) {
            List<Entry> group = groups.get(e.getName());
            if (group == null) {
                group = new ArrayList<Entry>();
                groups.put(e.getName(), group);
            }
            group.add(e);
        }
        StringBuilder sb = new StringBuilder();
        int garbled = 0;
        for (Entry e : entries) {
            if (e.isGarbled()) {
                garbled++;
            }
        }
        sb.append("fonts: ").append(entries.size()).append(" font objects, ")
                .append(groups.size()).append(" distinct, ").append(garbled).append(" garbled\n");
        for (Map.Entry<String, List<Entry>> group : groups.entrySet()) {
            int used = 0;
            int mapped = 0;
            int low = 0;
            for (Entry e : group.getValue()) {
                used += e.getUsedCodes();
                mapped += e.getMappedCodes();
                low += e.getLowConfidence();
            }
            sb.append(group.getKey())
                    .append("  fonts=").append(group.getValue().size());
            if (used > 0) {
                sb.append(" codes=").append(used).append(" mapped=").append(mapped)
                        .append(" low=").append(low);
                boolean anyGarbled = false;
                for (Entry e : group.getValue()) {
                    anyGarbled |= e.isGarbled();
                }
                if (anyGarbled) {
                    sb.append("  GARBLED");
                }
            } else {
                sb.append(" (no text)");
            }
            String hint = group.getValue().get(0).getReferenceFontHint();
            if (hint != null) {
                sb.append("  reference font: ").append(hint);
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
