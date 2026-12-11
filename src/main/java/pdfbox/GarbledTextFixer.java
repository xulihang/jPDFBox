package pdfbox;

import java.awt.geom.GeneralPath;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDCIDFont;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDSimpleFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1CFont;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.pdmodel.font.PDVectorFont;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Repairs PDFs whose text copies as garbage because their fonts have no usable
 * Unicode mapping.
 *
 * <p>The repair is done by rendering every glyph that is actually used in the
 * document and comparing its image with the glyphs of reference fonts supplied
 * by the caller (system fonts are used when none are configured).  The matches
 * are written back as ToUnicode CMaps.  Rendering is untouched.</p>
 *
 * <pre>
 * GarbledTextFixer.Options options = new GarbledTextFixer.Options();
 * options.addReferenceFont(new File("FangZhengShuSongJianTi-1.ttf"));
 * GarbledTextFixer.Result result = GarbledTextFixer.repair(document, options);
 * document.save("fixed.pdf");
 * System.out.println(result.toText());
 * </pre>
 *
 * <p>This is a best-effort feature.  When a glyph cannot be identified with
 * sufficient confidence it is listed in the result; the caller can add a manual
 * override with {@link Options#addOverride(String, char)}.</p>
 */
public final class GarbledTextFixer {

    private GarbledTextFixer() {
    }

    // ------------------------------------------------------------------
    // Public options / result
    // ------------------------------------------------------------------

    public static final class Options {
        private final List<File> referenceFonts = new ArrayList<File>();
        private final Map<String, String> overrides = new HashMap<String, String>();
        private boolean autoLoadSystemFonts = true;
        private int maxReferenceFonts = 12;
        private double minScore = 0.82;
        private double minMargin = 0.0;
        private boolean preferAscii = true;
        private boolean useContext = true;
        private boolean forceRepair = false;
        private boolean verbose = false;
        private File cacheDir = new File(System.getProperty("user.home"), ".jpdfbox/glyphcache");

        public Options addReferenceFont(File file) {
            if (file != null) {
                referenceFonts.add(file);
            }
            return this;
        }

        public Options addReferenceFontDirectory(File directory) {
            if (directory == null || !directory.isDirectory()) {
                return this;
            }
            File[] files = directory.listFiles();
            if (files == null) {
                return this;
            }
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc")) {
                    referenceFonts.add(f);
                }
            }
            return this;
        }

        /**
         * Adds a manual correction. The key is returned by
         * {@link Result#fontKey(FontStat, int)}, for example
         * {@code "YHZIZA+FzBookMaker0DlFont0#ab12cd34#0x21"}.
         */
        public Options addOverride(String key, char unicode) {
            if (key != null && unicode != 0) {
                overrides.put(key, String.valueOf(unicode));
            }
            return this;
        }

        /**
         * Loads manual corrections from a UTF-8 text file.  Each non-empty,
         * non-comment line is {@code fontKey#0xCODE=character}.  The keys are
         * the ones printed in {@link Result#toText()}.
         */
        public Options loadOverrides(File file) throws IOException {
            if (file == null || !file.isFile()) {
                return this;
            }
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq > 0 && eq + 1 < line.length()) {
                    String key = line.substring(0, eq).trim();
                    int hash = key.lastIndexOf('#');
                    if (hash > 0) {
                        key = key.substring(0, hash + 1)
                                + key.substring(hash + 1).toLowerCase(Locale.ROOT);
                    }
                    overrides.put(key, line.substring(eq + 1));
                }
            }
            return this;
        }

        public Options setAutoLoadSystemFonts(boolean value) {
            this.autoLoadSystemFonts = value;
            return this;
        }

        public Options setMaxReferenceFonts(int value) {
            this.maxReferenceFonts = Math.max(1, value);
            return this;
        }

        public Options setMinScore(double value) {
            this.minScore = value;
            return this;
        }

        public Options setMinMargin(double value) {
            this.minMargin = value;
            return this;
        }

        public Options setPreferAscii(boolean value) {
            this.preferAscii = value;
            return this;
        }

        public Options setUseContext(boolean value) {
            this.useContext = value;
            return this;
        }

        /**
         * Rebuild the ToUnicode map of every font even when the font already
         * has one. Useful for PDFs whose ToUnicode table exists but maps the
         * glyphs to wrong characters.
         */
        public Options setForceRepair(boolean value) {
            this.forceRepair = value;
            return this;
        }

        public Options setVerbose(boolean value) {
            this.verbose = value;
            return this;
        }

        public Options setCacheDir(File dir) {
            this.cacheDir = dir;
            return this;
        }
    }

    public static final class FontStat {
        private final String baseFont;
        private final String fontKey;
        private int usedCodes;
        private int mappedCodes;
        private int lowConfidence;
        private boolean garbled;
        private boolean repaired;

        FontStat(String baseFont, String fontKey) {
            this.baseFont = baseFont;
            this.fontKey = fontKey;
        }

        public String getBaseFont() {
            return baseFont;
        }

        public String getFontKey() {
            return fontKey;
        }

        public int getUsedCodes() {
            return usedCodes;
        }

        public int getMappedCodes() {
            return mappedCodes;
        }

        public int getLowConfidence() {
            return lowConfidence;
        }

        public boolean isGarbled() {
            return garbled;
        }

        public boolean isRepaired() {
            return repaired;
        }
    }

    public static final class Result {
        private int fontsScanned;
        private int fontsGarbled;
        private int fontsRepaired;
        private int codesUsed;
        private int codesMapped;
        private int lowConfidence;
        private long millis;
        private final List<String> messages = new ArrayList<String>();
        private final List<FontStat> fonts = new ArrayList<FontStat>();
        private final Map<String, String> lowConfidenceDetails = new LinkedHashMap<String, String>();

        public int getFontsScanned() {
            return fontsScanned;
        }

        public int getFontsGarbled() {
            return fontsGarbled;
        }

        /**
         * True when enough fonts/codes are broken that running the repair is
         * worthwhile. A handful of decorative fonts without Unicode text does
         * not make an otherwise readable document "garbled".
         */
        public boolean needsRepair() {
            int withText = 0;
            int totalCodes = 0;
            int garbledFonts = 0;
            int garbledCodes = 0;
            for (FontStat s : fonts) {
                if (s.usedCodes > 0) {
                    withText++;
                    totalCodes += s.usedCodes;
                }
                if (s.garbled) {
                    garbledFonts++;
                    garbledCodes += s.usedCodes;
                }
            }
            if (totalCodes == 0) {
                return false;
            }
            return garbledCodes >= Math.max(5, (int) Math.ceil(totalCodes * 0.05))
                    || garbledFonts >= Math.max(2, (int) Math.ceil(withText * 0.25));
        }

        public int getFontsRepaired() {
            return fontsRepaired;
        }

        public int getCodesUsed() {
            return codesUsed;
        }

        public int getCodesMapped() {
            return codesMapped;
        }

        public int getLowConfidence() {
            return lowConfidence;
        }

        public List<FontStat> getFonts() {
            return Collections.unmodifiableList(fonts);
        }

        public Map<String, String> getLowConfidenceDetails() {
            return Collections.unmodifiableMap(lowConfidenceDetails);
        }

        public List<String> getMessages() {
            return Collections.unmodifiableList(messages);
        }

        /** Key to use with {@link Options#addOverride(String, char)}. */
        public String fontKey(FontStat stat, int code) {
            return stat.getFontKey() + "#0x" + Integer.toHexString(code);
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("fonts scanned: ").append(fontsScanned)
                    .append(", garbled: ").append(fontsGarbled)
                    .append(", repaired: ").append(fontsRepaired).append('\n');
            sb.append("codes used: ").append(codesUsed)
                    .append(", mapped: ").append(codesMapped)
                    .append(", low confidence: ").append(lowConfidence).append('\n');
            sb.append("time: ").append(millis).append(" ms\n");
            for (String m : messages) {
                sb.append("  ").append(m).append('\n');
            }
            for (FontStat f : fonts) {
                if (f.isGarbled()) {
                    String hint = ReferenceFonts.suggest(f.getBaseFont());
                    sb.append(String.format("%s  codes=%d mapped=%d low=%d%s%s%n",
                            f.getBaseFont(), f.getUsedCodes(), f.getMappedCodes(),
                            f.getLowConfidence(), f.isRepaired() ? "" : "  (NOT REPAIRED)",
                            hint != null ? "  best reference font: " + hint : ""));
                }
            }
            if (!lowConfidenceDetails.isEmpty()) {
                sb.append("low confidence glyphs (add overrides with these keys):\n");
                for (Map.Entry<String, String> e : lowConfidenceDetails.entrySet()) {
                    sb.append("  ").append(e.getKey()).append("  ").append(e.getValue()).append('\n');
                }
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------
    // Internal state
    // ------------------------------------------------------------------

    private static final class FontInfo {
        final PDFont font;
        final COSDictionary cos;
        final String baseFont;
        final String fontKey;
        final LinkedHashSet<Integer> usedCodes = new LinkedHashSet<Integer>();
        final Map<Integer, Match> matches = new HashMap<Integer, Match>();
        final Map<Integer, String> finalMap = new LinkedHashMap<Integer, String>();
        final Set<Integer> blankCodes = new LinkedHashSet<Integer>();
        boolean garbled;
        boolean likelyCjk;
        boolean forceRepair;
        boolean toUnicodeParsed;
        Map<Integer, String> toUnicodeMap;

        FontInfo(PDFont font, String baseFont, String fontKey) {
            this.font = font;
            this.cos = font.getCOSObject();
            this.baseFont = baseFont;
            this.fontKey = fontKey;
        }
    }

    private static final class Match {
        final String unicode;
        final double score;
        final String second;
        final double secondScore;
        final String bank;

        Match(String unicode, double score, String second, double secondScore, String bank) {
            this.unicode = unicode;
            this.score = score;
            this.second = second;
            this.secondScore = secondScore;
            this.bank = bank;
        }

        double margin() {
            return score - secondScore;
        }
    }

    private static final class Glyph {
        final long fingerprint;
        final float[] full;
        final float[] coarse;
        final double widthRatio;
        final double heightRatio;

        Glyph(long fingerprint, float[] full, float[] coarse,
              double widthRatio, double heightRatio) {
            this.fingerprint = fingerprint;
            this.full = full;
            this.coarse = coarse;
            this.widthRatio = widthRatio;
            this.heightRatio = heightRatio;
        }
    }

    private static final class Item {
        final FontInfo info;
        final int code;
        char ch;

        Item(FontInfo info, int code) {
            this.info = info;
            this.code = code;
        }
    }

    /**
     * Lists the fonts of the document without changing it: how many codes each
     * font uses and how many of them already have a usable Unicode mapping.
     */
    public static Result scan(PDDocument document) throws IOException {
        Logger.getLogger("org.apache.pdfbox.pdmodel.font").setLevel(Level.SEVERE);
        Result result = new Result();
        Map<COSDictionary, FontInfo> fontMap = new IdentityHashMap<COSDictionary, FontInfo>();
        collectFonts(document, fontMap);
        collectUsage(document, fontMap, result);
        for (FontInfo info : fontMap.values()) {
            result.fontsScanned++;
            FontStat stat = new FontStat(info.baseFont, info.fontKey);
            stat.usedCodes = info.usedCodes.size();
            result.codesUsed += info.usedCodes.size();
            if (!info.usedCodes.isEmpty()) {
                boolean fake = hasFakeUnicode(info);
                info.forceRepair = false;
                info.garbled = fake || isGarbled(info);
                stat.garbled = info.garbled;
                if (info.garbled) {
                    result.fontsGarbled++;
                }
            }
            result.fonts.add(stat);
        }
        fillMappedCounts(fontMap, result);
        result.millis = 0;
        return result;
    }

    /** Sets mappedCodes for the garbled fonts in the stats, before any repair. */
    private static void fillMappedCounts(Map<COSDictionary, FontInfo> fontMap, Result result) {
        Map<String, FontStat> byKey = new HashMap<String, FontStat>();
        for (FontStat s : result.fonts) {
            byKey.put(s.getFontKey(), s);
        }
        for (FontInfo info : fontMap.values()) {
            FontStat stat = byKey.get(info.fontKey);
            if (stat == null) {
                continue;
            }
            int mapped = 0;
            for (int code : info.usedCodes) {
                if (isValidUnicode(unicodeFor(info, code))) {
                    mapped++;
                }
            }
            Map<Integer, String> map = toUnicodeMap(info);
            if (mapped == 0 && map != null && !map.isEmpty()) {
                mapped = Math.min(info.usedCodes.size(), map.size());
            }
            stat.mappedCodes = mapped;
        }
    }

    // ------------------------------------------------------------------
    // Main entry point
    // ------------------------------------------------------------------

    public static Result repair(PDDocument document, Options options) throws IOException {
        long t0 = System.currentTimeMillis();
        if (options == null) {
            options = new Options();
        }
        // Missing ToUnicode entries otherwise produce one warning per glyph.
        Logger.getLogger("org.apache.pdfbox.pdmodel.font").setLevel(Level.SEVERE);
        Result result = new Result();

        Map<COSDictionary, FontInfo> fontMap = new IdentityHashMap<COSDictionary, FontInfo>();
        collectFonts(document, fontMap);
        List<List<Item>> pages = collectUsage(document, fontMap, result);

        List<FontInfo> broken = new ArrayList<FontInfo>();
        for (FontInfo info : fontMap.values()) {
            result.fontsScanned++;
            FontStat stat = new FontStat(info.baseFont, info.fontKey);
            stat.usedCodes = info.usedCodes.size();
            result.codesUsed += info.usedCodes.size();
            if (!info.usedCodes.isEmpty()) {
                boolean fake = hasFakeUnicode(info);
                info.forceRepair = options.forceRepair || fake;
                info.garbled = options.forceRepair || fake || isGarbled(info);
                stat.garbled = info.garbled;
                if (info.garbled) {
                    broken.add(info);
                }
            }
            result.fonts.add(stat);
        }
        result.fontsGarbled = broken.size();
        if (broken.isEmpty()) {
            result.millis = System.currentTimeMillis() - t0;
            result.messages.add("No font with missing Unicode mappings was found.");
            return result;
        }
        fillMappedCounts(fontMap, result);

        List<GlyphReferenceIndex.RefFont> banks = loadReferenceBanks(options, result);
        if (banks.isEmpty()) {
            result.messages.add("No reference font could be loaded; no glyph was repaired.");
            result.millis = System.currentTimeMillis() - t0;
            return result;
        }

        for (FontInfo info : broken) {
            if (options.verbose) {
                System.out.println("[GarbledTextFixer] matching " + info.baseFont
                        + " (" + info.usedCodes.size() + " codes)");
            }
            matchFont(info, banks, options, result);
        }

        if (options.useContext) {
            refineWithContext(pages, broken, options);
            normalizePass(pages, broken, options);
        }
        applyFinalMapping(broken, options, result);

        int repaired = 0;
        for (FontInfo info : broken) {
            if (!info.finalMap.isEmpty()) {
                writeToUnicode(document, info);
                repaired++;
            }
        }
        result.fontsRepaired = repaired;

        // fill the per-font stats
        Map<String, FontStat> byKey = new HashMap<String, FontStat>();
        for (FontStat s : result.fonts) {
            byKey.put(s.getFontKey(), s);
        }
        for (FontInfo info : broken) {
            FontStat stat = byKey.get(info.fontKey);
            if (stat == null) {
                continue;
            }
            stat.mappedCodes = info.finalMap.size();
            stat.repaired = !info.finalMap.isEmpty();
            for (Map.Entry<Integer, Match> e : info.matches.entrySet()) {
                Match m = e.getValue();
                if (m == null) {
                    continue;
                }
                String key = info.fontKey + "#0x" + Integer.toHexString(e.getKey());
                String override = options.overrides.get(key);
                if (override == null && (m.score < 0.95 || m.margin() < 0.02)) {
                    stat.lowConfidence++;
                    result.lowConfidence++;
                    result.lowConfidenceDetails.put(key,
                            String.format("%s %.3f / %s %.3f", m.unicode, m.score,
                                    m.second == null ? "-" : m.second, m.secondScore));
                }
            }
        }
        result.codesMapped = 0;
        for (FontInfo info : broken) {
            result.codesMapped += info.finalMap.size();
        }
        result.millis = System.currentTimeMillis() - t0;
        return result;
    }

    /** Convenience method that opens, repairs and saves a document. */
    public static Result repairFile(File input, File output, Options options) throws IOException {
        PDDocument document = PDDocument.load(input);
        try {
            Result result = repair(document, options);
            document.save(output);
            return result;
        } finally {
            document.close();
        }
    }

    // ------------------------------------------------------------------
    // Font collection and usage
    // ------------------------------------------------------------------

    private static void collectFonts(PDDocument document, final Map<COSDictionary, FontInfo> fonts) {
        Set<COSDictionary> visited = new java.util.HashSet<COSDictionary>();
        for (PDPage page : document.getPages()) {
            walkResources(page.getResources(), fonts, visited, 0);
        }
    }

    private static void walkResources(PDResources resources,
                                      Map<COSDictionary, FontInfo> fonts,
                                      Set<COSDictionary> visited,
                                      int depth) {
        if (resources == null || depth > 32) {
            return;
        }
        COSDictionary dict = resources.getCOSObject();
        if (dict == null || !visited.add(dict)) {
            return;
        }
        for (COSName name : resources.getFontNames()) {
            try {
                PDFont font = resources.getFont(name);
                if (font != null) {
                    addFont(font, fonts);
                }
            } catch (IOException e) {
                // A broken font on one page must not stop the scan.
            }
        }
        for (COSName name : resources.getXObjectNames()) {
            try {
                PDXObject xobj = resources.getXObject(name);
                if (xobj instanceof PDFormXObject) {
                    walkResources(((PDFormXObject) xobj).getResources(), fonts, visited, depth + 1);
                }
            } catch (IOException e) {
                // ignore broken forms
            }
        }
    }

    private static FontInfo addFont(PDFont font, Map<COSDictionary, FontInfo> fonts) {
        if (font == null) {
            return null;
        }
        COSDictionary cos = font.getCOSObject();
        FontInfo info = fonts.get(cos);
        if (info != null) {
            return info;
        }
        String base = font.getName();
        if (base == null || base.isEmpty()) {
            try {
                if (font.getFontDescriptor() != null) {
                    base = font.getFontDescriptor().getFontName();
                }
            } catch (Exception e) {
                base = null;
            }
        }
        if (base == null || base.isEmpty()) {
            base = "Font";
        }
        String key = base + "#" + fontFingerprint(font);
        info = new FontInfo(font, base, key);
        fonts.put(cos, info);
        return info;
    }

    private static String fontFingerprint(PDFont font) {
        try {
            COSDictionary desc = fontDescriptor(font);
            if (desc != null) {
                for (COSName name : new COSName[]{
                        COSName.getPDFName("FontFile"), COSName.getPDFName("FontFile2"),
                        COSName.getPDFName("FontFile3")}) {
                    COSBase file = desc.getDictionaryObject(name);
                    if (file instanceof COSStream) {
                        byte[] data = readAll(((COSStream) file).createInputStream());
                        MessageDigest md = MessageDigest.getInstance("SHA-1");
                        byte[] digest = md.digest(data);
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < 4; i++) {
                            sb.append(String.format("%02x", digest[i]));
                        }
                        return sb.toString();
                    }
                }
            }
        } catch (Exception e) {
            // fall through
        }
        return "00000000";
    }

    private static COSDictionary fontDescriptor(PDFont font) {
        COSDictionary cos = font.getCOSObject();
        if (font instanceof PDType0Font) {
            PDCIDFont descendant = ((PDType0Font) font).getDescendantFont();
            if (descendant != null) {
                return descendant.getFontDescriptor() == null
                        ? null : descendant.getFontDescriptor().getCOSObject();
            }
        }
        COSBase base = cos.getDictionaryObject(COSName.getPDFName("FontDescriptor"));
        return base instanceof COSDictionary ? (COSDictionary) base : null;
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static List<List<Item>> collectUsage(PDDocument document,
                                                 final Map<COSDictionary, FontInfo> fonts,
                                                 Result result) throws IOException {
        final List<List<Item>> pages = new ArrayList<List<Item>>();
        for (int i = 0; i < document.getNumberOfPages(); i++) {
            pages.add(new ArrayList<Item>());
        }
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition text) {
                PDFont font = text.getFont();
                FontInfo info = addFont(font, fonts);
                int page = getCurrentPageNo() - 1;
                if (info != null && page >= 0 && page < pages.size()) {
                    int[] codes = text.getCharacterCodes();
                    if (codes == null || codes.length == 0) {
                        codes = new int[]{text.getUnicode() == null || text.getUnicode().isEmpty()
                                ? -1 : text.getUnicode().codePointAt(0)};
                    }
                    for (int code : codes) {
                        if (code < 0) {
                            continue;
                        }
                        info.usedCodes.add(code);
                        pages.get(page).add(new Item(info, code));
                    }
                }
                super.processTextPosition(text);
            }
        };
        stripper.setSortByPosition(false);
        stripper.setSuppressDuplicateOverlappingText(false);
        stripper.getText(document);
        return pages;
    }

    // ------------------------------------------------------------------
    // Detection
    // ------------------------------------------------------------------

    private static boolean isGarbled(FontInfo info) {
        Map<Integer, String> map = toUnicodeMap(info);
        if (map != null && !map.isEmpty()) {
            int total = 0;
            int valid = 0;
            int step = Math.max(1, map.size() / 16);
            int index = 0;
            for (String u : map.values()) {
                if (index++ % step != 0) {
                    continue;
                }
                total++;
                if (isValidUnicode(u)) {
                    valid++;
                }
            }
            if (total == 0) {
                return false;
            }
            if (valid >= Math.ceil(total * 0.5)) {
                // The table looks valid, but it may map CJK glyphs to Latin.
                return hasFakeUnicode(info);
            }
            return true;
        }
        int total = 0;
        int bad = 0;
        for (int code : info.usedCodes) {
            total++;
            if (!isValidUnicode(unicodeFor(info, code))) {
                bad++;
            }
        }
        if (total == 0) {
            return false;
        }
        // Sparse or PUA mappings only are a clear sign of a broken font.
        return bad >= Math.max(1, (int) Math.ceil(total * 0.5));
    }

    /**
     * True when the document contains at least one font that needs a repaired
     * Unicode mapping. This is the cheap check to run before calling
     * {@link #repair(PDDocument, Options)}.
     */
    public static boolean needsRepair(PDDocument document) throws IOException {
        return scan(document).needsRepair();
    }

    /**
     * Detects fonts whose ToUnicode table exists but maps real CJK glyphs to
     * Latin characters (the pattern produced by some FzBookMaker exports).
     * Such fonts are treated like fonts without ToUnicode and rebuilt from
     * glyph shapes.
     */
    private static boolean hasFakeUnicode(FontInfo info) {
        Map<Integer, String> map = toUnicodeMap(info);
        List<Integer> codes = new ArrayList<Integer>();
        if (map != null && !map.isEmpty()) {
            codes.addAll(map.keySet());
        } else {
            codes.addAll(info.usedCodes);
        }
        if (codes.isEmpty()) {
            return false;
        }
        int samples = 0;
        int cjkGlyphs = 0;
        int valid = 0;
        int latinMappings = 0;
        int step = Math.max(1, codes.size() / 16);
        int index = 0;
        for (int code : codes) {
            if (index++ % step != 0) {
                continue;
            }
            String u = map != null ? map.get(code) : unicodeFor(info, code);
            boolean ok = isValidUnicode(u);
            if (ok) {
                valid++;
                if (looksLatin(u)) {
                    latinMappings++;
                }
            }
            try {
                GeneralPath path = glyphPath(info.font, code);
                if (path != null && !path.getBounds2D().isEmpty()) {
                    double sx = info.font.getFontMatrix().getScaleX();
                    if (!(sx > 0) || Double.isNaN(sx)) {
                        sx = 0.001;
                    }
                    double w = path.getBounds2D().getWidth() * sx;
                    double h = path.getBounds2D().getHeight() * sx;
                    if (w >= 0.55 && h >= 0.55) {
                        cjkGlyphs++;
                    }
                }
            } catch (Exception ignored) {
                // A font that cannot expose a path is handled by isGarbled.
            }
            samples++;
            if (samples >= 16) {
                break;
            }
        }
        if (samples < 4 || cjkGlyphs < samples * 0.5) {
            return false;
        }
        return valid > 0 && latinMappings >= valid * 0.6;
    }

    private static boolean looksLatin(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp > 0xff) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Unicode from the font's own ToUnicode stream, falling back to PDFBox. */
    private static Map<Integer, String> toUnicodeMap(FontInfo info) {
        if (!info.toUnicodeParsed) {
            info.toUnicodeParsed = true;
            info.toUnicodeMap = parseToUnicode(info.font);
        }
        return info.toUnicodeMap;
    }

    private static String unicodeFor(FontInfo info, int code) {
        Map<Integer, String> map = toUnicodeMap(info);
        if (map != null) {
            String u = map.get(code);
            if (u != null) {
                return u;
            }
        }
        return safeToUnicode(info.font, code);
    }

    /**
     * Minimal ToUnicode CMap reader. PDFBox does not expose the raw table, and
     * some repaired files are only understood by other viewers; parsing the
     * bfchar/bfrange entries directly makes detection deterministic.
     */
    private static Map<Integer, String> parseToUnicode(PDFont font) {
        try {
            COSBase base = font.getCOSObject().getDictionaryObject(
                    COSName.getPDFName("ToUnicode"));
            if (!(base instanceof COSStream)) {
                return null;
            }
            byte[] data = readAll(((COSStream) base).createInputStream());
            String text = new String(data, StandardCharsets.ISO_8859_1);
            Map<Integer, String> map = new HashMap<Integer, String>();
            Matcher chars = Pattern.compile("beginbfchar(.*?)endbfchar",
                    Pattern.DOTALL).matcher(text);
            while (chars.find()) {
                Matcher pair = Pattern.compile("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
                        .matcher(chars.group(1));
                while (pair.find()) {
                    map.put(Integer.parseInt(pair.group(1), 16), decodeUtf16(pair.group(2)));
                }
            }
            Matcher ranges = Pattern.compile("beginbfrange(.*?)endbfrange",
                    Pattern.DOTALL).matcher(text);
            while (ranges.find()) {
                String block = ranges.group(1);
                Matcher simple = Pattern.compile(
                        "<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
                        .matcher(block);
                while (simple.find()) {
                    int lo = Integer.parseInt(simple.group(1), 16);
                    int hi = Integer.parseInt(simple.group(2), 16);
                    String target = decodeUtf16(simple.group(3));
                    for (int c = lo; c <= hi && c - lo < 65536; c++) {
                        map.put(c, incrementLast(target, c - lo));
                    }
                }
                Matcher arrays = Pattern.compile(
                        "<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*\\[(.*?)\\]",
                        Pattern.DOTALL).matcher(block);
                while (arrays.find()) {
                    int lo = Integer.parseInt(arrays.group(1), 16);
                    int hi = Integer.parseInt(arrays.group(2), 16);
                    Matcher target = Pattern.compile("<([0-9A-Fa-f]+)>")
                            .matcher(arrays.group(3));
                    int c = lo;
                    while (target.find() && c <= hi) {
                        map.put(c++, decodeUtf16(target.group(1)));
                    }
                }
            }
            return map;
        } catch (Exception e) {
            return null;
        }
    }

    private static String decodeUtf16(String hex) {
        if (hex == null || hex.isEmpty()) {
            return "";
        }
        if ((hex.length() & 1) == 1) {
            hex = hex + "0";
        }
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return new String(bytes, StandardCharsets.UTF_16BE);
    }

    private static String incrementLast(String value, int delta) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        char[] chars = value.toCharArray();
        chars[chars.length - 1] = (char) (chars[chars.length - 1] + delta);
        return new String(chars);
    }

    private static String safeToUnicode(PDFont font, int code) {
        try {
            return font.toUnicode(code);
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isValidUnicode(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        // U+FFFD REPLACEMENT CHARACTER
        if (s.indexOf('\uFFFD') >= 0) {
            return false;
        }
        if (s.startsWith("/")) {
            return false;
        }
        // Private subset glyph names such as G21, cid05505, glyph00012.
        if (s.matches("(?i)^(G[0-9A-F]{2,}|cid\\d+|glyph\\d+|glyph[0-9A-F]+)$")) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isISOControl(c) && c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return false;
            }
            // Private Use Area
            if (c >= '\uE000' && c <= '\uF8FF') {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Reference fonts
    // ------------------------------------------------------------------

    private static List<GlyphReferenceIndex.RefFont> loadReferenceBanks(Options options,
                                                                         Result result) {
        LinkedHashSet<File> files = new LinkedHashSet<File>();
        for (File f : options.referenceFonts) {
            addReferenceFile(files, f);
        }
        if (options.autoLoadSystemFonts && files.isEmpty()) {
            for (File dir : defaultFontDirectories()) {
                File[] list = dir.listFiles();
                if (list == null) {
                    continue;
                }
                for (File f : list) {
                    addReferenceFile(files, f);
                    if (files.size() >= options.maxReferenceFonts * 4) {
                        break;
                    }
                }
            }
        }
        List<GlyphReferenceIndex.RefFont> banks = new ArrayList<GlyphReferenceIndex.RefFont>();
        List<Integer> charset = null;
        for (File file : files) {
            if (banks.size() >= options.maxReferenceFonts) {
                break;
            }
            try {
                if (charset == null) {
                    charset = GlyphReferenceIndex.defaultCharset();
                }
                long t = System.currentTimeMillis();
                GlyphReferenceIndex.RefFont bank =
                        GlyphReferenceIndex.load(file, charset, options.cacheDir);
                if (bank.size() > 20) {
                    banks.add(bank);
                    result.messages.add("reference font: " + bank.name
                            + " (" + bank.size() + " glyphs, "
                            + (System.currentTimeMillis() - t) + " ms)");
                }
            } catch (Exception e) {
                if (options.verbose) {
                    System.err.println("[GarbledTextFixer] cannot load " + file + ": " + e);
                }
            }
        }
        return banks;
    }

    private static void addReferenceFile(LinkedHashSet<File> files, File f) {
        if (f == null) {
            return;
        }
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list == null) {
                return;
            }
            for (File child : list) {
                addReferenceFile(files, child);
            }
            return;
        }
        String name = f.getName().toLowerCase(Locale.ROOT);
        if (!f.isFile() || !(name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc"))) {
            return;
        }
        if (!isInterestingFontName(name)) {
            return;
        }
        files.add(f);
    }

    private static boolean isInterestingFontName(String name) {
        return name.matches(".*(sim|hei|song|kai|fang|yahei|msyh|st|fz|sourcehan|noto|alibaba|"
                + "hy|wenquan|hua|times|arial|calibri|georgia|cambria|bookman|gothic|mincho).*");
    }

    private static List<File> defaultFontDirectories() {
        List<File> dirs = new ArrayList<File>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String windir = System.getenv("WINDIR");
            if (windir != null) {
                dirs.add(new File(windir, "Fonts"));
            }
            String local = System.getenv("LOCALAPPDATA");
            if (local != null) {
                dirs.add(new File(local, "Microsoft/Windows/Fonts"));
            }
        } else if (os.contains("mac")) {
            dirs.add(new File("/System/Library/Fonts"));
            dirs.add(new File("/Library/Fonts"));
        } else {
            dirs.add(new File("/usr/share/fonts"));
            dirs.add(new File("/usr/local/share/fonts"));
        }
        return dirs;
    }

    // ------------------------------------------------------------------
    // Glyph extraction and matching
    // ------------------------------------------------------------------

    private static GeneralPath glyphPath(PDFont font, int code) throws IOException {
        if (font instanceof PDType3Font) {
            return null;
        }
        if (font instanceof PDVectorFont) {
            return ((PDVectorFont) font).getPath(code);
        }
        if (font instanceof PDType1CFont) {
            String name = ((PDType1CFont) font).codeToName(code);
            return name == null ? null : ((PDType1CFont) font).getPath(name);
        }
        if (font instanceof PDSimpleFont) {
            String name = ((PDSimpleFont) font).getEncoding().getName(code);
            return name == null ? null : ((PDSimpleFont) font).getPath(name);
        }
        return null;
    }

    private static Glyph extractGlyph(PDFont font, int code) {
        try {
            GeneralPath path = glyphPath(font, code);
            if (path == null || path.getBounds2D().isEmpty()) {
                return null;
            }
            double scaleX = font.getFontMatrix().getScaleX();
            if (!(scaleX > 0) || Double.isNaN(scaleX)) {
                scaleX = 0.001;
            }
            double scale = GlyphReferenceIndex.EM * scaleX;
            java.awt.image.BufferedImage img =
                    GlyphReferenceIndex.rasterize(path, scale, true);
            float[] full = GlyphReferenceIndex.feature(img, GlyphReferenceIndex.FULL);
            float[] coarse = GlyphReferenceIndex.feature(img, GlyphReferenceIndex.COARSE);
            if (full == null || coarse == null) {
                return null;
            }
            long fp = GlyphReferenceIndex.fingerprint(img, GlyphReferenceIndex.FULL);
            java.awt.geom.Rectangle2D b = path.getBounds2D();
            double wr = b.getWidth() * scale / GlyphReferenceIndex.EM;
            double hr = b.getHeight() * scale / GlyphReferenceIndex.EM;
            return new Glyph(fp, full, coarse, wr, hr);
        } catch (Exception e) {
            return null;
        }
    }

    private static void matchFont(final FontInfo info,
                                  final List<GlyphReferenceIndex.RefFont> banks,
                                  final Options options,
                                  Result result) {
        final LinkedHashMap<Long, Glyph> uniques = new LinkedHashMap<Long, Glyph>();
        Map<Integer, Long> codeFingerprint = new HashMap<Integer, Long>();
        for (int code : info.usedCodes) {
            Glyph g = extractGlyph(info.font, code);
            if (g == null) {
                info.blankCodes.add(code);
                continue;
            }
            codeFingerprint.put(code, g.fingerprint);
            if (!uniques.containsKey(g.fingerprint)) {
                uniques.put(g.fingerprint, g);
            }
        }
        if (uniques.isEmpty()) {
            return;
        }

        double avgW = 0;
        double avgH = 0;
        for (Glyph g : uniques.values()) {
            avgW += g.widthRatio;
            avgH += g.heightRatio;
        }
        avgW /= Math.max(1, uniques.size());
        avgH /= Math.max(1, uniques.size());
        info.likelyCjk = avgW >= 0.62 && avgH >= 0.62;
        final List<GlyphReferenceIndex.RefFont> selected = banks;
        final Map<Long, Match> matched = new ConcurrentHashMap<Long, Match>();
        final double asciiBonus = options.preferAscii ? 0.03 : 0.0;
        uniques.entrySet().parallelStream().forEach(entry -> {
            Glyph g = entry.getValue();
            Match best = null;
            for (GlyphReferenceIndex.RefFont bank : selected) {
                Match m = matchGlyph(g, bank, asciiBonus, info.likelyCjk, 0);
                if (m != null && (best == null || m.score > best.score)) {
                    best = m;
                }
            }
            if (best != null) {
                matched.put(entry.getKey(), best);
            }
        });

        Map<Integer, Match> byCode = new HashMap<Integer, Match>();
        for (Map.Entry<Integer, Long> e : codeFingerprint.entrySet()) {
            Match m = matched.get(e.getValue());
            if (m != null) {
                byCode.put(e.getKey(), m);
            }
        }
        info.matches.putAll(byCode);
        if (options.verbose) {
            System.out.println("[GarbledTextFixer] " + info.baseFont
                    + " avgW=" + String.format("%.2f", avgW)
                    + " avgH=" + String.format("%.2f", avgH)
                    + " cjk=" + info.likelyCjk
                    + " class=" + classifyFont(info));
        }

        // If the font is clearly a digit / Greek / punctuation font, match it
        // again with that character repertoire only.  This removes the
        // visually similar look-alikes that a broad search would otherwise pick.
        int cls = classifyFont(info);
        if (cls != 0) {
            final int classFilter = cls;
            final Map<Long, Match> refined = new ConcurrentHashMap<Long, Match>();
            uniques.entrySet().parallelStream().forEach(entry -> {
                Glyph g = entry.getValue();
                Match best = null;
                for (GlyphReferenceIndex.RefFont bank : selected) {
                    Match m = matchGlyph(g, bank, asciiBonus, info.likelyCjk, classFilter);
                    if (m != null && (best == null || m.score > best.score)) {
                        best = m;
                    }
                }
                if (best != null) {
                    refined.put(entry.getKey(), best);
                }
            });
            byCode.clear();
            for (Map.Entry<Integer, Long> e : codeFingerprint.entrySet()) {
                Match m = refined.get(e.getValue());
                if (m != null) {
                    byCode.put(e.getKey(), m);
                }
            }
            info.matches.clear();
            info.matches.putAll(byCode);
        }
    }

    private static int classifyFont(FontInfo info) {
        int total = 0, digits = 0, greek = 0, punct = 0;
        for (Match m : info.matches.values()) {
            if (m == null || m.unicode.isEmpty()) {
                continue;
            }
            int cp = m.unicode.codePointAt(0);
            total++;
            if (cp >= '0' && cp <= '9') {
                digits++;
            } else if (cp >= 0x370 && cp <= 0x3ff) {
                greek++;
            } else if (isPunctLike(cp)) {
                punct++;
            }
        }
        if (total < 4) {
            return 0;
        }
        if (digits >= total * 0.6) {
            return 1;
        }
        if (greek >= total * 0.25) {
            return 2;
        }
        if (punct >= total * 0.5) {
            return 3;
        }
        return 0;
    }

    private static boolean isPunctLike(int cp) {
        if (cp < 0x80) {
            return !isAsciiLetter((char) cp) && !(cp >= '0' && cp <= '9');
        }
        return (cp >= 0x2000 && cp <= 0x206f)
                || (cp >= 0x2190 && cp <= 0x27bf)
                || (cp >= 0x3000 && cp <= 0x303f)
                || (cp >= 0xfe10 && cp <= 0xfe6f)
                || (cp >= 0xff01 && cp <= 0xff65)
                || (cp >= 0x2100 && cp <= 0x214f)
                || (cp >= 0x2150 && cp <= 0x2183);
    }

    private static boolean classAllows(int cp, int classFilter) {
        switch (classFilter) {
            case 1:
                return cp >= '0' && cp <= '9';
            case 2:
                return (cp >= 0x370 && cp <= 0x3ff)
                        || (cp >= 0x2200 && cp <= 0x22ff)
                        || cp == '=' || cp == '+' || cp == '-' || cp == 0x2212
                        || cp == 0x00d7 || cp == 0x00f7 || cp == 0x00b7
                        || cp == 0x2264 || cp == 0x2265
                        || cp == '<' || cp == '>' || cp == '(' || cp == ')'
                        || cp == '[' || cp == ']' || cp == '{' || cp == '}';
            case 3:
                return isPunctLike(cp);
            default:
                return true;
        }
    }

    private static Match matchGlyph(Glyph g, GlyphReferenceIndex.RefFont bank,
                                    double asciiBonus, boolean cjkOnly, int classFilter) {
        final int K = 48;
        int[] indices = new int[K];
        double[] scores = new double[K];
        int size = 0;
        for (int i = 0; i < bank.coarse.length; i++) {
            int cp = bank.codepoints[i];
            if (!candidateAllowed(cp, cjkOnly) || !classAllows(cp, classFilter)) {
                continue;
            }
            double s = GlyphReferenceIndex.similarity(g.coarse, bank.coarse[i]);
            if (asciiBonus > 0 && isAscii(cp)) {
                s += asciiBonus;
            }
            if (size < K || s > scores[size - 1]) {
                int pos = size < K ? size : K - 1;
                while (pos > 0 && scores[pos - 1] < s) {
                    scores[pos] = scores[pos - 1];
                    indices[pos] = indices[pos - 1];
                    pos--;
                }
                scores[pos] = s;
                indices[pos] = i;
                if (size < K) {
                    size++;
                }
            }
        }
        String bestChar = null;
        double bestScore = -1;
        String secondChar = null;
        double secondScore = -1;
        for (int k = 0; k < size; k++) {
            int i = indices[k];
            int cp = bank.codepoints[i];
            if (!candidateAllowed(cp, cjkOnly) || !classAllows(cp, classFilter)) {
                continue;
            }
            double s = GlyphReferenceIndex.similarity(g.full, bank.full[i]);
            if (asciiBonus > 0 && isAscii(cp)) {
                s += asciiBonus;
            }
            String ch = new String(Character.toChars(cp));
            if (bestChar == null) {
                bestChar = ch;
                bestScore = s;
            } else if (ch.equals(bestChar)) {
                if (s > bestScore) {
                    bestScore = s;
                }
            } else if (s > bestScore) {
                secondChar = bestChar;
                secondScore = bestScore;
                bestChar = ch;
                bestScore = s;
            } else if (secondChar == null || s > secondScore) {
                secondChar = ch;
                secondScore = s;
            }
        }
        if (bestChar == null) {
            return null;
        }
        if (secondChar == null) {
            secondChar = "";
            secondScore = bestScore;
        }
        return new Match(bestChar, bestScore, secondChar, secondScore, bank.name);
    }

    private static boolean isAscii(int cp) {
        return cp >= 0x20 && cp <= 0x7e;
    }

    // ------------------------------------------------------------------
    // Mapping / context
    // ------------------------------------------------------------------

    private static void refineWithContext(List<List<Item>> pages,
                                          List<FontInfo> broken,
                                          Options options) {
        Set<FontInfo> brokenSet = Collections.newSetFromMap(new IdentityHashMap<FontInfo, Boolean>());
        brokenSet.addAll(broken);
        Map<String, Map<Character, Integer>> votes =
                new HashMap<String, Map<Character, Integer>>();
        Map<String, Character> currentByKey = new HashMap<String, Character>();

        for (List<Item> page : pages) {
            if (page.isEmpty()) {
                continue;
            }
            // Fill initial chars.
            for (Item item : page) {
                item.ch = initialChar(item.info, item.code, brokenSet, options);
                currentByKey.put(System.identityHashCode(item.info) + "#" + item.code, item.ch);
            }
            for (int i = 0; i < page.size(); i++) {
                Item item = page.get(i);
                if (item.ch == 0 || !brokenSet.contains(item.info)) {
                    continue;
                }
                char prev = nearest(page, i, -1);
                char next = nearest(page, i, 1);
                Character desired = disambiguate(item.ch, prev, next);
                if (desired == null || desired == item.ch) {
                    continue;
                }
                String key = System.identityHashCode(item.info) + "#" + item.code;
                Map<Character, Integer> v = votes.get(key);
                if (v == null) {
                    v = new HashMap<Character, Integer>();
                    votes.put(key, v);
                }
                Integer n = v.get(desired);
                v.put(desired, n == null ? 1 : n + 1);
            }
        }

        for (Map.Entry<String, Map<Character, Integer>> e : votes.entrySet()) {
            String[] parts = e.getKey().split("#");
            if (parts.length != 2) {
                continue;
            }
            FontInfo info = null;
            for (FontInfo f : broken) {
                if (String.valueOf(System.identityHashCode(f)).equals(parts[0])) {
                    info = f;
                    break;
                }
            }
            if (info == null) {
                continue;
            }
            int code = Integer.parseInt(parts[1]);
            Character stored = currentByKey.get(e.getKey());
            char current = stored == null ? 0 : stored;
            char best = current;
            int bestCount = 0;
            int total = 0;
            for (Map.Entry<Character, Integer> v : e.getValue().entrySet()) {
                total += v.getValue();
                if (v.getValue() > bestCount) {
                    bestCount = v.getValue();
                    best = v.getKey();
                }
            }
            if (best != current && bestCount >= Math.max(1, (int) Math.ceil(total * 0.6))) {
                // A later phase reads this through the context override map.
                info.matches.put(code, new Match(String.valueOf(best), 1.0,
                        String.valueOf(current), 0.0, "CONTEXT"));
            }
        }
    }

    private static char initialChar(FontInfo info, int code, Set<FontInfo> broken, Options options) {
        String override = options.overrides.get(info.fontKey + "#0x" + Integer.toHexString(code));
        if (override != null && !override.isEmpty()) {
            return override.charAt(0);
        }
        if (broken.contains(info)) {
            Match m = info.matches.get(code);
            if (m != null && m.score >= (info.likelyCjk ? 0.60 : options.minScore)) {
                return m.unicode.charAt(0);
            }
        }
        if (!info.forceRepair) {
            String existing = unicodeFor(info, code);
            if (isValidUnicode(existing) && !existing.isEmpty()) {
                return existing.charAt(0);
            }
        }
        if (broken.contains(info) && info.blankCodes.contains(code)) {
            return ' ';
        }
        return 0;
    }

    private static char nearest(List<Item> page, int index, int step) {
        int i = index + step;
        int seen = 0;
        while (i >= 0 && i < page.size() && seen < 8) {
            char c = page.get(i).ch;
            if (c != 0 && !Character.isWhitespace(c)) {
                return c;
            }
            i += step;
            seen++;
        }
        return 0;
    }

    private static Character disambiguate(char ch, char prev, char next) {
        boolean digit = isDigit(prev) || isDigit(next);
        boolean lower = Character.isLowerCase(prev) || Character.isLowerCase(next);
        boolean upper = Character.isUpperCase(prev) || Character.isUpperCase(next);
        switch (ch) {
            case 'O':
            case 'o':
            case '0':
                if (digit) {
                    return '0';
                }
                break;
            case '1':
            case 'l':
            case 'I':
            case '|':
                if (digit) {
                    return '1';
                }
                if (lower) {
                    return 'l';
                }
                if (upper) {
                    return 'I';
                }
                break;
            case '\u00B7':
            case '.':
                if (digit) {
                    return '.';
                }
                break;
            case '\u00B0':
            case '\u3002':
            case '\u25CB':
                if (isCjk(prev) || isCjk(next)) {
                    return '\u3002';
                }
                if (isDigit(prev)) {
                    return '\u00B0';
                }
                break;
            case 'C':
            case 'c':
                if ((next == ')' || next == '\uFF09') && !Character.isLetter(prev)) {
                    return 'c';
                }
                break;
            default:
                break;
        }
        // Small-cap fonts often use an upper-case shaped glyph for lower-case
        // letters (or vice versa). Follow the surrounding word's case.
        if (ch < 0x80 && Character.isLetter(ch)) {
            if (Character.isLowerCase(prev) && Character.isLowerCase(next)
                    && Character.isUpperCase(ch)) {
                return Character.toLowerCase(ch);
            }
            if (Character.isUpperCase(prev) && Character.isUpperCase(next)
                    && Character.isLowerCase(ch)) {
                return Character.toUpperCase(ch);
            }
        }
        return null;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isCjkCodepoint(int cp) {
        return (cp >= 0x3400 && cp <= 0x9fff)
                || (cp >= 0xf900 && cp <= 0xfaff)
                || cp >= 0x20000;
    }

    private static boolean isCjkPunctuation(int cp) {
        return (cp >= 0x3000 && cp <= 0x303f)
                || (cp >= 0xfe10 && cp <= 0xfe6f)
                || (cp >= 0xff01 && cp <= 0xff65);
    }

    private static boolean candidateAllowed(int cp, boolean cjkOnly) {
        if (cjkOnly) {
            return isCjkCodepoint(cp);
        }
        // For Latin / digit / symbol fonts, keep the character repertoire that
        // such fonts actually use.  Fullwidth, Cyrillic and CJK look-alikes are
        // the main source of wrong choices.
        if (isCjkCodepoint(cp) || isCjkPunctuation(cp)) {
            return false;
        }
        if (cp >= 0xff00 && cp <= 0xffef) {
            return false;
        }
        if (cp >= 0x0400 && cp <= 0x04ff) {
            return false;
        }
        if (cp >= 0x2160 && cp <= 0x2183) {
            return false;
        }
        return true;
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || (c >= 0x3000 && c <= 0x303f);
    }

    /**
     * Second pass that normalizes look-alike characters and fixes the case of
     * small-cap Latin words.  This is deliberately conservative: it only
     * rewrites characters whose context makes the intended form clear.
     */
    private static void normalizePass(List<List<Item>> pages,
                                      List<FontInfo> broken,
                                      Options options) {
        Set<FontInfo> brokenSet = Collections.newSetFromMap(new IdentityHashMap<FontInfo, Boolean>());
        brokenSet.addAll(broken);
        for (List<Item> page : pages) {
            if (page.isEmpty()) {
                continue;
            }
            for (Item item : page) {
                item.ch = initialChar(item.info, item.code, brokenSet, options);
            }
            // fullwidth / Cyrillic / Greek look-alikes and digit contexts
            for (int i = 0; i < page.size(); i++) {
                Item item = page.get(i);
                if (item.ch == 0) {
                    continue;
                }
                char prev = nearest(page, i, -1);
                char next = nearest(page, i, 1);
                Character fixed = normalizeChar(item.ch, prev, next);
                if (fixed != null && fixed != item.ch) {
                    item.ch = fixed;
                    if (brokenSet.contains(item.info)) {
                        setContext(item.info, item.code, fixed);
                    }
                }
            }
            // small-cap words: "PreSSureveSSelS" -> "pressurevessels"
            for (int i = 0; i < page.size(); i++) {
                if (!isAsciiLetter(page.get(i).ch)) {
                    continue;
                }
                int j = i;
                int lower = 0;
                int upper = 0;
                while (j < page.size() && isAsciiLetter(page.get(j).ch)) {
                    char c = page.get(j).ch;
                    if (Character.isLowerCase(c)) {
                        lower++;
                    } else {
                        upper++;
                    }
                    j++;
                }
                if (lower > upper) {
                    for (int k = i; k < j; k++) {
                        Item item = page.get(k);
                        char c = item.ch;
                        if (Character.isUpperCase(c)) {
                            char lc = Character.toLowerCase(c);
                            item.ch = lc;
                            if (brokenSet.contains(item.info)) {
                                setContext(item.info, item.code, lc);
                            }
                        }
                    }
                }
                i = j - 1;
            }
        }
    }

    private static void setContext(FontInfo info, int code, char ch) {
        info.matches.put(code, new Match(String.valueOf(ch), 1.0,
                String.valueOf(ch), 1.0, "CONTEXT"));
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isAsciiPunct(char c) {
        return c >= 0x20 && c <= 0x7e && !isAsciiLetter(c) && !isDigit(c);
    }

    private static Character normalizeChar(char ch, char prev, char next) {
        boolean nearAscii = isAsciiLetter(prev) || isAsciiLetter(next)
                || isDigit(prev) || isDigit(next)
                || isAsciiPunct(prev) || isAsciiPunct(next);
        // Fullwidth forms -> ASCII (when used in a Latin/numeric context).
        if (ch >= 0xff01 && ch <= 0xff5e && nearAscii) {
            return (char) (ch - 0xfee0);
        }
        char alike = lookalikeAscii(ch);
        if (alike != 0 && nearAscii) {
            // After changing script, apply the digit rule once more.
            if ((alike == 'O' || alike == 'o') && (isDigit(prev) || isDigit(next))) {
                return '0';
            }
            return alike;
        }
        if ((ch == 'O' || ch == 'o') && (isDigit(prev) || isDigit(next))) {
            return '0';
        }
        if ((ch == ']' || ch == 'l' || ch == 'I' || ch == '|'
                || ch == 'i' || ch == '\u0131')
                && (isDigit(prev) || isDigit(next))) {
            return '1';
        }
        if ((ch == 'M' || ch == 'm') && (isDigit(prev) || isDigit(next))
                && (isDigit(prev) || isCjk(prev) || prev == 0)
                && (isDigit(next) || isCjk(next) || next == 0)) {
            return '%';
        }
        return null;
    }

    private static char lookalikeAscii(char ch) {
        switch (ch) {
            // Cyrillic
            case '\u0410': return 'A';
            case '\u0412': return 'B';
            case '\u0421': return 'C';
            case '\u0415': return 'E';
            case '\u041D': return 'H';
            case '\u0406': return 'I';
            case '\u041A': return 'K';
            case '\u041C': return 'M';
            case '\u041E': return 'O';
            case '\u0420': return 'P';
            case '\u0405': return 'S';
            case '\u0422': return 'T';
            case '\u0425': return 'X';
            case '\u0423': return 'Y';
            case '\u0430': return 'a';
            case '\u0435': return 'e';
            case '\u043E': return 'o';
            case '\u0440': return 'p';
            case '\u0441': return 'c';
            case '\u0443': return 'y';
            case '\u0445': return 'x';
            // Greek capitals that are drawn like Latin capitals
            case '\u0391': return 'A';
            case '\u0392': return 'B';
            case '\u0395': return 'E';
            case '\u0396': return 'Z';
            case '\u0397': return 'H';
            case '\u0399': return 'I';
            case '\u039A': return 'K';
            case '\u039C': return 'M';
            case '\u039D': return 'N';
            case '\u039F': return 'O';
            case '\u03A1': return 'P';
            case '\u03A4': return 'T';
            case '\u03A5': return 'Y';
            case '\u03A7': return 'X';
            default:
                return 0;
        }
    }

    private static void applyFinalMapping(List<FontInfo> broken, Options options, Result result) {
        for (FontInfo info : broken) {
            for (int code : info.usedCodes) {
                String override = options.overrides.get(
                        info.fontKey + "#0x" + Integer.toHexString(code));
                if (override != null && !override.isEmpty()) {
                    info.finalMap.put(code, override);
                    continue;
                }
                Match m = info.matches.get(code);
                double threshold = info.likelyCjk ? Math.min(options.minScore, 0.60) : options.minScore;
                if (m != null && m.unicode != null && !m.unicode.isEmpty()
                        && (m.score >= threshold || "CONTEXT".equals(m.bank))) {
                    info.finalMap.put(code, m.unicode);
                    continue;
                }
                if (!info.forceRepair) {
                    String existing = unicodeFor(info, code);
                    if (isValidUnicode(existing) && !existing.isEmpty()) {
                        info.finalMap.put(code, existing);
                        continue;
                    }
                }
                if (info.blankCodes.contains(code)) {
                    info.finalMap.put(code, " ");
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // ToUnicode writing
    // ------------------------------------------------------------------

    private static void writeToUnicode(PDDocument document, FontInfo info) throws IOException {
        boolean twoByte = info.font instanceof PDType0Font;
        byte[] cmap = buildCMap(info.finalMap, twoByte);
        PDStream stream = new PDStream(document);
        OutputStream os = stream.createOutputStream(COSName.FLATE_DECODE);
        try {
            os.write(cmap);
        } finally {
            os.close();
        }
        info.cos.setItem(COSName.getPDFName("ToUnicode"), stream.getCOSObject());
    }

    private static byte[] buildCMap(Map<Integer, String> mapping, boolean twoByte) {
        StringBuilder sb = new StringBuilder();
        sb.append("/CIDInit /ProcSet findresource begin\n")
                .append("12 dict begin\n")
                .append("begincmap\n")
                .append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n")
                .append("/CMapName /Adobe-Identity-UCS def\n")
                .append("/CMapType 2 def\n")
                .append("1 begincodespacerange\n")
                .append(twoByte ? "<0000> <FFFF>\n" : "<00> <FF>\n")
                .append("endcodespacerange\n");
        List<Map.Entry<Integer, String>> entries =
                new ArrayList<Map.Entry<Integer, String>>(mapping.entrySet());
        entries.sort((a, b) -> Integer.compare(a.getKey(), b.getKey()));
        int written = 0;
        for (int i = 0; i < entries.size(); i += 100) {
            int end = Math.min(entries.size(), i + 100);
            sb.append(end - i).append(" beginbfchar\n");
            for (int k = i; k < end; k++) {
                Map.Entry<Integer, String> e = entries.get(k);
                int code = e.getKey();
                if ((!twoByte && code > 0xff) || (twoByte && code > 0xffff)) {
                    continue;
                }
                String src = String.format(twoByte ? "<%04X>" : "<%02X>", code);
                String dst = "<" + hexUTF16(e.getValue()) + ">";
                sb.append(src).append(' ').append(dst).append('\n');
                written++;
            }
            sb.append("endbfchar\n");
        }
        if (written == 0) {
            sb.append("1 beginbfchar\n<00> <0000>\nendbfchar\n");
        }
        sb.append("endcmap\n")
                .append("CMapName currentdict /CMap defineresource pop\n")
                .append("end\nend\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static String hexUTF16(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_16BE);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Small helpers used by the wrapper
    // ------------------------------------------------------------------

    /** Splits a semicolon separated list of font files/directories. */
    public static List<File> parseFontPaths(String paths) {
        List<File> out = new ArrayList<File>();
        if (paths == null || paths.trim().isEmpty()) {
            return out;
        }
        for (String part : paths.split("[;\\n]")) {
            String p = part.trim();
            if (!p.isEmpty()) {
                out.add(new File(p));
            }
        }
        return out;
    }
}
