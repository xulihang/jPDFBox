package pdfbox;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reference glyph bank used by {@link GarbledTextFixer}.
 *
 * <p>Every reference font is rendered into two small grayscale descriptors per
 * character: a 32x32 feature used for the final comparison and a 16x16 feature
 * used as a cheap first pass.  The descriptors are cached on disk because
 * building a bank for a CJK font takes a few seconds.</p>
 */
final class GlyphReferenceIndex {

    static final int EM = 100;      // glyph em size in pixels
    static final int CAN = 200;     // raster canvas
    static final int OX = 90;       // glyph origin x inside the canvas
    static final int BY = 150;      // baseline y inside the canvas
    static final int FULL = 32;
    static final int COARSE = 16;
    static final int EXTRA = 5;
    static final int FULL_DIM = FULL * FULL + EXTRA;
    static final int COARSE_DIM = COARSE * COARSE + EXTRA;
    static final int CACHE_VERSION = 3;

    /** A reference font and its rendered character bank. */
    static final class RefFont {
        final String name;
        final String path;
        final int[] codepoints;
        final float[][] full;
        final float[][] coarse;
        final boolean cjkBank;

        RefFont(String name, String path, int[] codepoints, float[][] full, float[][] coarse) {
            this.name = name;
            this.path = path;
            this.codepoints = codepoints;
            this.full = full;
            this.coarse = coarse;
            int cjk = 0;
            for (int cp : codepoints) {
                if ((cp >= 0x3400 && cp <= 0x9fff) || (cp >= 0xf900 && cp <= 0xfaff)) {
                    cjk++;
                }
            }
            this.cjkBank = codepoints.length > 0 && cjk > codepoints.length * 0.3;
        }

        int size() {
            return codepoints.length;
        }
    }

    private GlyphReferenceIndex() {
    }

    // ------------------------------------------------------------------
    // Public entry points
    // ------------------------------------------------------------------

    static RefFont load(File file, List<Integer> charset, File cacheDir) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("Reference font not found: " + file);
        }
        File cache = cacheFile(file, charset, cacheDir);
        RefFont cached = readCache(cache);
        if (cached != null) {
            return cached;
        }
        RefFont built = build(file, charset);
        writeCache(cache, built);
        return built;
    }

    static List<Integer> defaultCharset() {
        LinkedHashSet<Integer> set = new LinkedHashSet<Integer>();
        for (int c = 0x20; c <= 0x7e; c++) {
            set.add(c);
        }
        // GB2312 (6763 hanzi + symbols)
        Charset gb = Charset.forName("GB2312");
        for (int b1 = 0xa1; b1 <= 0xf7; b1++) {
            for (int b2 = 0xa1; b2 <= 0xfe; b2++) {
                String s = new String(new byte[]{(byte) b1, (byte) b2}, gb);
                if (s.length() == 1 && s.charAt(0) != '\uFFFD') {
                    set.add((int) s.charAt(0));
                }
            }
        }
        addRange(set, 0x0370, 0x0400);  // Greek
        addRange(set, 0x2000, 0x2070);  // general punctuation
        addRange(set, 0x2190, 0x2300);  // arrows + math
        addRange(set, 0x2460, 0x2500);  // enclosed alphanumerics
        addRange(set, 0x25a0, 0x27c0);  // shapes / dingbats
        addRange(set, 0x3000, 0x3040);  // CJK punctuation
        addRange(set, 0xfe10, 0xfe70);  // CJK compatibility forms
        addRange(set, 0xff00, 0xfff0);  // fullwidth forms
        return new ArrayList<Integer>(set);
    }

    private static void addRange(LinkedHashSet<Integer> set, int from, int to) {
        for (int c = from; c < to; c++) {
            if (Character.isValidCodePoint(c)) {
                set.add(c);
            }
        }
    }

    // ------------------------------------------------------------------
    // Bank building
    // ------------------------------------------------------------------

    private static RefFont build(File file, List<Integer> charset) throws IOException {
        Font base;
        try {
            base = loadAwtFont(file);
        } catch (FontFormatException e) {
            throw new IOException("Unsupported reference font: " + file, e);
        }
        final Font font = base.deriveFont((float) EM);
        final FontRenderContext frc = new FontRenderContext(null, true, false);
        final int n = charset.size();
        final float[][] full = new float[n][];
        final float[][] coarse = new float[n][];
        final int[] cps = new int[n];
        final int[] count = new int[]{0};

        java.util.stream.IntStream.range(0, n).parallel().forEach(i -> {
            int cp = charset.get(i);
            if (!font.canDisplay(cp)) {
                return;
            }
            BufferedImage img = renderReference(font, frc, cp);
            if (img == null) {
                return;
            }
            float[] f = feature(img, FULL);
            if (f == null) {
                return;
            }
            float[] c = feature(img, COARSE);
            if (c == null) {
                return;
            }
            cps[i] = cp;
            full[i] = f;
            coarse[i] = c;
            synchronized (count) {
                count[0]++;
            }
        });

        int[] outCps = new int[count[0]];
        float[][] outFull = new float[count[0]][];
        float[][] outCoarse = new float[count[0]][];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (full[i] != null) {
                outCps[k] = cps[i];
                outFull[k] = full[i];
                outCoarse[k] = coarse[i];
                k++;
            }
        }
        String name = base.getFontName(Locale.ROOT);
        return new RefFont(name, file.getAbsolutePath(), outCps, outFull, outCoarse);
    }

    private static Font loadAwtFont(File file) throws IOException, FontFormatException {
        String lower = file.getName().toLowerCase(Locale.ROOT);
        Font[] fonts;
        if (lower.endsWith(".ttc")) {
            fonts = Font.createFonts(file);
        } else {
            fonts = new Font[]{Font.createFont(Font.TRUETYPE_FONT, file)};
        }
        if (fonts == null || fonts.length == 0) {
            throw new FontFormatException("No fonts in " + file);
        }
        Font best = fonts[0];
        int bestScore = -1;
        for (Font f : fonts) {
            int score = 0;
            // Representative Simplified Chinese characters
            String probe = "\u4E2D\u534E\u4EBA\u6C11\u5171\u548C\u56FD\u538B\u529B\u5BB9\u5668";
            for (char ch : probe.toCharArray()) {
                if (f.canDisplay(ch)) {
                    score++;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = f;
            }
        }
        return best;
    }

    static BufferedImage renderReference(Font font, FontRenderContext frc, int codepoint) {
        String s = new String(Character.toChars(codepoint));
        GlyphVector gv = font.createGlyphVector(frc, s);
        if (gv.getNumGlyphs() == 0) {
            return null;
        }
        Shape outline = gv.getOutline();
        if (outline == null || outline.getBounds2D().isEmpty()) {
            return null;
        }
        return rasterize(outline, 1.0, false);
    }

    /** Rasterizes a glyph outline. PDF glyphs are y-up (flipY), AWT outlines are y-down. */
    static BufferedImage rasterize(Shape shape, double scale, boolean flipY) {
        BufferedImage img = new BufferedImage(CAN, CAN, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, CAN, CAN);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            AffineTransform at = new AffineTransform();
            at.translate(OX, BY);
            at.scale(scale, flipY ? -scale : scale);
            g.setColor(Color.BLACK);
            g.fill(at.createTransformedShape(shape));
        } finally {
            g.dispose();
        }
        return img;
    }

    // ------------------------------------------------------------------
    // Features
    // ------------------------------------------------------------------

    /**
     * Crops the ink bounding box, stretches it to size x size and appends a few
     * geometric values (aspect, width/em, height/em, vertical and horizontal
     * centers).  Returns null for blank glyphs.
     */
    static float[] feature(BufferedImage img, int size) {
        int minX = CAN, minY = CAN, maxX = -1, maxY = -1;
        for (int y = 0; y < CAN; y++) {
            for (int x = 0; x < CAN; x++) {
                int v = img.getRaster().getSample(x, y, 0);
                if (v < 250) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) {
            return null;
        }
        BufferedImage small = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = small.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, size, size,
                    minX, minY, maxX + 1, maxY + 1, null);
        } finally {
            g.dispose();
        }
        float[] v = new float[size * size + EXTRA];
        double norm = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float val = (255 - small.getRaster().getSample(x, y, 0)) / 255f;
                v[y * size + x] = val;
                norm += val * val;
            }
        }
        double n = Math.sqrt(norm);
        if (n <= 0) {
            return null;
        }
        for (int i = 0; i < size * size; i++) {
            v[i] /= n;
        }
        int w = maxX - minX + 1;
        int h = maxY - minY + 1;
        double cy = (BY - (minY + maxY) / 2.0) / EM;
        double cx = ((minX + maxX) / 2.0 - OX) / EM;
        float[] extra = {
                (float) (w / (double) h),
                w / (float) EM,
                h / (float) EM,
                (float) cy,
                (float) (cx * 0.5)
        };
        for (int i = 0; i < EXTRA; i++) {
            v[size * size + i] = extra[i] * 0.35f;
        }
        double n2 = 0;
        for (float x : v) {
            n2 += (double) x * x;
        }
        n2 = Math.sqrt(n2);
        if (n2 > 0) {
            for (int i = 0; i < v.length; i++) {
                v[i] /= n2;
            }
        }
        return v;
    }

    static double similarity(float[] a, float[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) {
            s += (double) a[i] * b[i];
        }
        return s;
    }

    /** Stable 64-bit fingerprint of the rasterized glyph (before normalization). */
    static long fingerprint(BufferedImage img, int size) {
        // Resize to a canonical grid first so tiny raster differences do not matter.
        BufferedImage small = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = small.createGraphics();
        try {
            g.drawImage(img, 0, 0, size, size, null);
        } finally {
            g.dispose();
        }
        long h = 0xcbf29ce484222325L;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                h ^= small.getRaster().getSample(x, y, 0);
                h *= 0x100000001b3L;
            }
        }
        return h;
    }

    // ------------------------------------------------------------------
    // Cache
    // ------------------------------------------------------------------

    private static File cacheFile(File font, List<Integer> charset, File cacheDir) throws IOException {
        if (cacheDir == null) {
            cacheDir = new File(System.getProperty("user.home"), ".jpdfbox/glyphcache");
        }
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw new IOException("Cannot create cache directory " + cacheDir);
        }
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-1");
        } catch (Exception e) {
            throw new IOException(e);
        }
        md.update(font.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        md.update(Long.toString(font.length()).getBytes(StandardCharsets.US_ASCII));
        md.update(Long.toString(font.lastModified()).getBytes(StandardCharsets.US_ASCII));
        md.update(Integer.toString(CACHE_VERSION).getBytes(StandardCharsets.US_ASCII));
        md.update(Integer.toString(FULL).getBytes(StandardCharsets.US_ASCII));
        md.update(Integer.toString(COARSE).getBytes(StandardCharsets.US_ASCII));
        for (Integer cp : charset) {
            md.update((byte) (cp >> 16));
            md.update((byte) (cp >> 8));
            md.update((byte) (int) cp);
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return new File(cacheDir, sb + ".bin.gz");
    }

    private static RefFont readCache(File file) {
        if (!file.isFile()) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(new FileInputStream(file))))) {
            if (in.readInt() != CACHE_VERSION) {
                return null;
            }
            String name = in.readUTF();
            String path = in.readUTF();
            int n = in.readInt();
            int[] cps = new int[n];
            float[][] full = new float[n][];
            float[][] coarse = new float[n][];
            for (int i = 0; i < n; i++) {
                cps[i] = in.readInt();
                float[] f = new float[FULL_DIM];
                for (int j = 0; j < FULL_DIM; j++) {
                    f[j] = in.readFloat();
                }
                float[] c = new float[COARSE_DIM];
                for (int j = 0; j < COARSE_DIM; j++) {
                    c[j] = in.readFloat();
                }
                full[i] = f;
                coarse[i] = c;
            }
            return new RefFont(name, path, cps, full, coarse);
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeCache(File file, RefFont font) {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(new FileOutputStream(file))))) {
            out.writeInt(CACHE_VERSION);
            out.writeUTF(font.name);
            out.writeUTF(font.path);
            out.writeInt(font.size());
            for (int i = 0; i < font.size(); i++) {
                out.writeInt(font.codepoints[i]);
                for (float f : font.full[i]) {
                    out.writeFloat(f);
                }
                for (float f : font.coarse[i]) {
                    out.writeFloat(f);
                }
            }
        } catch (IOException e) {
            // A cache failure must not fail the repair.
            file.delete();
        }
    }
}
