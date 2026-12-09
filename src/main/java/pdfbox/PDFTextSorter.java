package pdfbox;

import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;
import org.apache.pdfbox.util.Matrix;

/**
 * Reorders the text blocks of a page in the content stream so that text
 * extraction (copy/paste, OCR pipeline, ...) reports them in the order of
 * caller supplied text boxes.
 *
 * <p>A "text block" is a {@code BT ... ET} sequence, together with the
 * enclosing {@code q ... Q} / {@code BDC ... EMC} containers when those wrap
 * exactly this one text block. Reordering happens at the outermost level that
 * still allows the blocks to be moved independently, so graphics state and
 * positions are preserved.</p>
 *
 * <p>Boxes are matched to text blocks geometrically (they should contain the
 * block). Unmatched blocks keep their original relative order and position in
 * the stream.</p>
 */
public final class PDFTextSorter {

    private PDFTextSorter() {
    }

    /**
     * Reorders the text of one page.
     *
     * @param document PDF document, already loaded
     * @param pageNum  1-based page number
     * @param boxes    text boxes in reading order. Each entry is
     *                 "left,top,width,height"; values may be separated by
     *                 commas or whitespace.
     * @param normalized true when the box values are fractions of the page
     *                 size (0..1), false when they are points
     * @return number of text blocks that were matched to a box and reordered
     */
    public static int sortPage(PDDocument document, int pageNum, List<String> boxes, boolean normalized)
            throws IOException {
        if (boxes == null || boxes.size() < 2) {
            return 0;
        }
        PDPage page = document.getPage(pageNum - 1);
        List<Rectangle2D.Float> targetBoxes = toUserBoxes(page, boxes, normalized);

        List<Object> tokens = new ArrayList<Object>();
        PDFStreamParser parser = new PDFStreamParser(page);
        parser.parse();
        tokens.addAll(parser.getTokens());
        parser.close();

        List<Unit> groups = findTextGroups(tokens);
        if (groups.size() < 2) {
            System.out.println("SortTextByBoxes: found " + groups.size() + " reorderable text block(s), nothing to do.");
            return 0;
        }

        List<TextBlock> blocks = measure(page, tokens, groups);
        int[] boxOfGroup = match(targetBoxes, blocks);
        int matched = 0;
        for (int b : boxOfGroup) {
            if (b >= 0) {
                matched++;
            }
        }
        if (matched < 2) {
            System.out.println("SortTextByBoxes: matched " + matched + " text block(s), nothing to reorder.");
            return matched;
        }

        // Replace the matched blocks, in place, by the blocks reordered according
        // to their box index. Unmatched blocks keep their original slots.
        List<Integer> matchedGroups = new ArrayList<Integer>();
        for (int i = 0; i < groups.size(); i++) {
            if (boxOfGroup[i] >= 0) {
                matchedGroups.add(i);
            }
        }
        Collections.sort(matchedGroups, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Integer.compare(boxOfGroup[a], boxOfGroup[b]);
            }
        });
        Unit[] newOrder = new Unit[groups.size()];
        int next = 0;
        for (int i = 0; i < groups.size(); i++) {
            if (boxOfGroup[i] >= 0) {
                newOrder[i] = groups.get(matchedGroups.get(next++));
            } else {
                newOrder[i] = groups.get(i);
            }
        }

        List<Object> reordered = new ArrayList<Object>(tokens.size());
        int cursor = 0;
        for (int slot = 0; slot < groups.size(); slot++) {
            Unit original = groups.get(slot);
            while (cursor < original.start) {
                reordered.add(tokens.get(cursor++));
            }
            Unit source = newOrder[slot];
            for (int t = source.start; t < source.end; t++) {
                reordered.add(tokens.get(t));
            }
            cursor = original.end;
        }
        while (cursor < tokens.size()) {
            reordered.add(tokens.get(cursor++));
        }

        writePageContents(document, page, reordered);
        System.out.println("SortTextByBoxes: reordered " + matched + " of " + groups.size()
                + " text block(s) on page " + pageNum + ".");
        for (int i = 0; i < groups.size(); i++) {
            System.out.println("  slot " + i + (boxOfGroup[i] >= 0 ? " <- box " + boxOfGroup[i] : " (unchanged)")
                    + ": " + blocks.get(i).text);
        }
        return matched;
    }

    // ------------------------------------------------------------------
    // Content stream parsing
    // ------------------------------------------------------------------

    /** A balanced group of tokens: an operator pair (q/Q, BT/ET, BMC/BDC/EMC). */
    private static final class Unit {
        final String kind;
        final int start;
        int end;
        final List<Unit> children = new ArrayList<Unit>();
        final List<Integer> leaves = new ArrayList<Integer>();

        Unit(String kind, int start) {
            this.kind = kind;
            this.start = start;
        }
    }

    private static boolean isOperator(Object token, String name) {
        return token instanceof Operator && name.equals(((Operator) token).getName());
    }

    private static Unit buildTree(List<Object> tokens) {
        Unit root = new Unit("root", 0);
        Deque<Unit> stack = new ArrayDeque<Unit>();
        stack.push(root);
        for (int i = 0; i < tokens.size(); i++) {
            Object token = tokens.get(i);
            Unit current = stack.peek();
            if (!(token instanceof Operator)) {
                current.leaves.add(i);
                continue;
            }
            String name = ((Operator) token).getName();
            if ("q".equals(name) || "BT".equals(name) || "BMC".equals(name) || "BDC".equals(name)) {
                int unitStart = i;
                if ("BMC".equals(name) || "BDC".equals(name)) {
                    // Keep the tag operands ("/P<</MCID 0>>") with their BDC/EMC pair.
                    while (unitStart > 0 && !(tokens.get(unitStart - 1) instanceof Operator)) {
                        unitStart--;
                    }
                    while (!current.leaves.isEmpty()
                            && current.leaves.get(current.leaves.size() - 1) >= unitStart) {
                        current.leaves.remove(current.leaves.size() - 1);
                    }
                }
                Unit unit = new Unit(name, unitStart);
                current.children.add(unit);
                stack.push(unit);
            } else if ("Q".equals(name) || "ET".equals(name) || "EMC".equals(name)) {
                if (closes(stack.peek().kind, name)) {
                    Unit unit = stack.pop();
                    unit.end = i + 1;
                } else {
                    current.leaves.add(i);
                }
            } else {
                current.leaves.add(i);
            }
        }
        while (stack.size() > 1) {
            stack.pop().end = tokens.size();
        }
        root.end = tokens.size();
        return root;
    }

    private static boolean closes(String open, String close) {
        if ("Q".equals(close)) {
            return "q".equals(open);
        }
        if ("ET".equals(close)) {
            return "BT".equals(open);
        }
        return "EMC".equals(close) && ("BMC".equals(open) || "BDC".equals(open));
    }

    private static boolean containsText(Unit unit) {
        if ("BT".equals(unit.kind)) {
            return true;
        }
        for (Unit child : unit.children) {
            if (containsText(child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Finds the set of sibling text units that can safely be moved about each
     * other: descend while a container has a single text-bearing child, and stop
     * at the first level with two or more text-bearing children.
     */
    private static List<Unit> findTextGroups(List<Object> tokens) {
        Unit root = buildTree(tokens);
        List<Unit> groups = new ArrayList<Unit>();
        if (collectGroups(root, tokens, groups) && groups.size() >= 2) {
            return groups;
        }
        return new ArrayList<Unit>();
    }

    private static boolean collectGroups(Unit unit, List<Object> tokens, List<Unit> out) {
        if ("BT".equals(unit.kind)) {
            out.add(unit);
            return true;
        }
        List<Unit> textChildren = new ArrayList<Unit>();
        for (Unit child : unit.children) {
            if (containsText(child)) {
                textChildren.add(child);
            }
        }
        if (textChildren.size() >= 2) {
            // Moving a block across a cm operator at this level would change its
            // transformation matrix, so refuse to reorder this level.
            int from = textChildren.get(0).start;
            int to = textChildren.get(textChildren.size() - 1).end;
            for (int index : unit.leaves) {
                if (index > from && index < to && isOperator(tokens.get(index), "cm")) {
                    return false;
                }
            }
            out.addAll(textChildren);
            return true;
        }
        if (textChildren.size() == 1) {
            return collectGroups(textChildren.get(0), tokens, out);
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Bounding boxes of text blocks
    // ------------------------------------------------------------------

    private static final class TextBlock {
        final float[] bbox = { Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
        final StringBuilder text = new StringBuilder();
        boolean hasText;

        void add(float x0, float y0, float x1, float y1) {
            bbox[0] = Math.min(bbox[0], Math.min(x0, x1));
            bbox[1] = Math.min(bbox[1], Math.min(y0, y1));
            bbox[2] = Math.max(bbox[2], Math.max(x0, x1));
            bbox[3] = Math.max(bbox[3], Math.max(y0, y1));
            hasText = true;
        }
    }

    private static List<TextBlock> measure(PDPage page, List<Object> tokens, List<Unit> groups) {
        List<TextBlock> blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < groups.size(); i++) {
            blocks.add(new TextBlock());
        }
        PDResources resources = page.getResources();
        TextState state = new TextState();
        state.resources = resources;
        int groupIndex = 0;
        for (int i = 0; i < tokens.size(); i++) {
            while (groupIndex < groups.size() && i >= groups.get(groupIndex).end) {
                groupIndex++;
            }
            boolean insideGroup = groupIndex < groups.size()
                    && i >= groups.get(groupIndex).start && i < groups.get(groupIndex).end;
            TextBlock block = insideGroup ? blocks.get(groupIndex) : null;
            state.processToken(tokens, i, block);
        }
        return blocks;
    }

    /** Text/graphics state machine used to compute glyph boxes in user space. */
    private static final class TextState {
        PDResources resources;
        Matrix ctm = new Matrix();
        final Deque<Matrix> ctmStack = new ArrayDeque<Matrix>();
        Matrix tm = new Matrix();
        Matrix tlm = new Matrix();
        PDFont font;
        float fontSize;
        float charSpacing;
        float wordSpacing;
        float horizontalScaling = 1f;
        float leading;
        float rise;

        private static float number(List<COSBase> operands, int index) {
            if (index >= operands.size() || !(operands.get(index) instanceof COSNumber)) {
                return 0f;
            }
            return ((COSNumber) operands.get(index)).floatValue();
        }

        void processToken(List<Object> tokens, int index, TextBlock block) {
            Object token = tokens.get(index);
            if (!(token instanceof Operator)) {
                return;
            }
            String name = ((Operator) token).getName();
            List<COSBase> operands = operandsBefore(tokens, index);
            if ("q".equals(name)) {
                ctmStack.push(ctm.clone());
            } else if ("Q".equals(name)) {
                if (!ctmStack.isEmpty()) {
                    ctm = ctmStack.pop();
                }
            } else if ("cm".equals(name)) {
                if (operands.size() >= 6) {
                    ctm.concatenate(new Matrix(number(operands, 0), number(operands, 1), number(operands, 2),
                            number(operands, 3), number(operands, 4), number(operands, 5)));
                }
            } else if ("BT".equals(name)) {
                tm = new Matrix();
                tlm = new Matrix();
            } else if ("Tf".equals(name)) {
                fontSize = number(operands, 1);
                if (resources != null && !operands.isEmpty() && operands.get(0) instanceof COSName) {
                    try {
                        font = resources.getFont((COSName) operands.get(0));
                    } catch (IOException e) {
                        font = null;
                    }
                }
            } else if ("Tc".equals(name)) {
                charSpacing = number(operands, 0);
            } else if ("Tw".equals(name)) {
                wordSpacing = number(operands, 0);
            } else if ("Tz".equals(name)) {
                horizontalScaling = number(operands, 0) / 100f;
            } else if ("TL".equals(name)) {
                leading = number(operands, 0);
            } else if ("Ts".equals(name)) {
                rise = number(operands, 0);
            } else if ("Tm".equals(name)) {
                if (operands.size() >= 6) {
                    tm = new Matrix(number(operands, 0), number(operands, 1), number(operands, 2),
                            number(operands, 3), number(operands, 4), number(operands, 5));
                    tlm = tm.clone();
                }
            } else if ("Td".equals(name) || "TD".equals(name)) {
                float tx = number(operands, 0);
                float ty = number(operands, 1);
                if ("TD".equals(name)) {
                    leading = -ty;
                }
                tlm.translate(tx, ty);
                tm = tlm.clone();
            } else if ("T*".equals(name)) {
                nextLine();
            } else if ("Tj".equals(name)) {
                if (!operands.isEmpty() && operands.get(0) instanceof COSString) {
                    tm.translate(showRun((COSString) operands.get(0), 0f, block), 0);
                }
            } else if ("'".equals(name)) {
                nextLine();
                if (!operands.isEmpty() && operands.get(0) instanceof COSString) {
                    tm.translate(showRun((COSString) operands.get(0), 0f, block), 0);
                }
            } else if ("\"".equals(name)) {
                wordSpacing = number(operands, 0);
                charSpacing = number(operands, 1);
                nextLine();
                if (operands.size() >= 3 && operands.get(2) instanceof COSString) {
                    tm.translate(showRun((COSString) operands.get(2), 0f, block), 0);
                }
            } else if ("TJ".equals(name)) {
                if (!operands.isEmpty() && operands.get(0) instanceof COSArray) {
                    showArray((COSArray) operands.get(0), block);
                }
            }
        }

        private void nextLine() {
            tlm.translate(0, -leading);
            tm = tlm.clone();
        }

        private void showArray(COSArray array, TextBlock block) {
            float offset = 0f;
            for (int i = 0; i < array.size(); i++) {
                COSBase element = array.getObject(i);
                if (element instanceof COSString) {
                    offset = showRun((COSString) element, offset, block);
                } else if (element instanceof COSNumber) {
                    offset -= ((COSNumber) element).floatValue() / 1000f * fontSize * horizontalScaling;
                }
            }
            tm.translate(offset, 0);
        }

        /**
         * Lays out one shown string starting at the given text-space offset and
         * records the glyph boxes. Returns the offset after the string.
         */
        private float showRun(COSString string, float offset, TextBlock block) {
            byte[] bytes = string.getBytes();
            ByteArrayInputStream in = new ByteArrayInputStream(bytes);
            float ascent = 0.75f;
            float descent = -0.25f;
            if (font != null) {
                PDFontDescriptor descriptor = font.getFontDescriptor();
                if (descriptor != null) {
                    if (descriptor.getAscent() != 0f) {
                        ascent = descriptor.getAscent() / 1000f;
                    }
                    if (descriptor.getDescent() != 0f) {
                        descent = descriptor.getDescent() / 1000f;
                    }
                }
            }
            Matrix position = tm.multiply(ctm);
            while (in.available() > 0) {
                int code;
                int remaining = in.available();
                try {
                    code = font == null ? in.read() : font.readCode(in);
                } catch (IOException e) {
                    break;
                }
                if (code < 0 || in.available() == remaining) {
                    break;
                }
                float width = 0.5f * fontSize;
                if (font != null) {
                    try {
                        width = font.getWidth(code) / 1000f * fontSize;
                    } catch (IOException e) {
                        // keep the fallback width
                    }
                }
                float advance = (width + charSpacing + (code == 32 ? wordSpacing : 0f)) * horizontalScaling;
                if (block != null) {
                    addGlyphBox(block, position, offset, offset + width * horizontalScaling, ascent, descent);
                    if (font != null) {
                        try {
                            String unicode = font.toUnicode(code);
                            if (unicode != null) {
                                block.text.append(unicode);
                            }
                        } catch (IOException e) {
                            // ignore, text is only used for diagnostics
                        }
                    }
                }
                offset += advance;
            }
            return offset;
        }

        private void addGlyphBox(TextBlock block, Matrix position, float x0, float x1,
                                 float ascent, float descent) {
            float y0 = rise + descent * fontSize;
            float y1 = rise + ascent * fontSize;
            Point2D.Float a = position.transformPoint(x0, y0);
            Point2D.Float b = position.transformPoint(x1, y0);
            Point2D.Float c = position.transformPoint(x0, y1);
            Point2D.Float d = position.transformPoint(x1, y1);
            block.add(a.x, a.y, b.x, b.y);
            block.add(c.x, c.y, d.x, d.y);
        }

        private static List<COSBase> operandsBefore(List<Object> tokens, int index) {
            List<COSBase> operands = new ArrayList<COSBase>();
            int i = index - 1;
            while (i >= 0 && !(tokens.get(i) instanceof Operator)) {
                operands.add(0, (COSBase) tokens.get(i));
                i--;
            }
            return operands;
        }
    }

    // ------------------------------------------------------------------
    // Matching boxes to text blocks
    // ------------------------------------------------------------------

    private static List<Rectangle2D.Float> toUserBoxes(PDPage page, List<String> boxes, boolean normalized) {
        PDRectangle frame = page.getCropBox();
        float width = frame.getWidth();
        float height = frame.getHeight();
        int rotation = ((page.getRotation() % 360) + 360) % 360;
        float displayWidth = (rotation == 90 || rotation == 270) ? height : width;
        float displayHeight = (rotation == 90 || rotation == 270) ? width : height;
        float scaleX = normalized ? displayWidth : 1f;
        float scaleY = normalized ? displayHeight : 1f;

        List<Rectangle2D.Float> result = new ArrayList<Rectangle2D.Float>();
        for (String box : boxes) {
            float[] values = parseBox(box);
            if (values == null) {
                System.out.println("SortTextByBoxes: ignoring malformed box: " + box);
                result.add(null);
                continue;
            }
            float left = values[0] * scaleX;
            float top = values[1] * scaleY;
            float right = (values[0] + values[2]) * scaleX;
            float bottom = (values[1] + values[3]) * scaleY;
            Point2D.Float p1 = displayToUser(left, top, frame, rotation);
            Point2D.Float p2 = displayToUser(right, bottom, frame, rotation);
            Rectangle2D.Float rect = new Rectangle2D.Float(
                    Math.min(p1.x, p2.x), Math.min(p1.y, p2.y),
                    Math.abs(p2.x - p1.x), Math.abs(p2.y - p1.y));
            result.add(rect);
        }
        return result;
    }

    private static float[] parseBox(String box) {
        if (box == null) {
            return null;
        }
        String[] parts = box.trim().split("[,\\s]+");
        if (parts.length != 4) {
            return null;
        }
        float[] values = new float[4];
        try {
            for (int i = 0; i < 4; i++) {
                values[i] = Float.parseFloat(parts[i]);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return values;
    }

    /**
     * Converts a point expressed in the displayed (rotated) page, origin at the
     * top-left corner, into PDF user space.
     */
    private static Point2D.Float displayToUser(float x, float y, PDRectangle frame, int rotation) {
        float w = frame.getWidth();
        float h = frame.getHeight();
        float llx = frame.getLowerLeftX();
        float lly = frame.getLowerLeftY();
        switch (rotation) {
            case 90:
                return new Point2D.Float(llx + y, lly + x);
            case 180:
                return new Point2D.Float(llx + w - x, lly + y);
            case 270:
                return new Point2D.Float(llx + w - y, lly + h - x);
            default:
                return new Point2D.Float(llx + x, lly + h - y);
        }
    }

    /**
     * Returns for every text block the index of the box it matched, or -1.
     * Each box and each block is used at most once.
     */
    private static int[] match(List<Rectangle2D.Float> boxes, List<TextBlock> blocks) {
        int[] boxOfGroup = new int[blocks.size()];
        for (int i = 0; i < boxOfGroup.length; i++) {
            boxOfGroup[i] = -1;
        }
        List<double[]> candidates = new ArrayList<double[]>();
        for (int b = 0; b < boxes.size(); b++) {
            Rectangle2D.Float box = boxes.get(b);
            if (box == null) {
                continue;
            }
            for (int g = 0; g < blocks.size(); g++) {
                TextBlock block = blocks.get(g);
                if (!block.hasText) {
                    continue;
                }
                Rectangle2D.Float rect = new Rectangle2D.Float(
                        block.bbox[0], block.bbox[1],
                        block.bbox[2] - block.bbox[0], block.bbox[3] - block.bbox[1]);
                double score = score(box, rect);
                if (score > 0) {
                    candidates.add(new double[] { score, b, g });
                }
            }
        }
        Collections.sort(candidates, new Comparator<double[]>() {
            @Override
            public int compare(double[] a, double[] b) {
                return Double.compare(b[0], a[0]);
            }
        });
        boolean[] usedBox = new boolean[boxes.size()];
        boolean[] usedBlock = new boolean[blocks.size()];
        for (double[] candidate : candidates) {
            int b = (int) candidate[1];
            int g = (int) candidate[2];
            if (!usedBox[b] && !usedBlock[g]) {
                usedBox[b] = true;
                usedBlock[g] = true;
                boxOfGroup[g] = b;
            }
        }
        return boxOfGroup;
    }

    private static double score(Rectangle2D.Float box, Rectangle2D.Float block) {
        if (box.isEmpty() || block.isEmpty()) {
            return 0;
        }
        double cx = block.getCenterX();
        double cy = block.getCenterY();
        Rectangle2D.Float intersection = new Rectangle2D.Float();
        Rectangle2D.intersect(box, block, intersection);
        double overlap = intersection.isEmpty() ? 0
                : intersection.getWidth() * intersection.getHeight();
        double blockArea = Math.max(block.getWidth() * block.getHeight(), 1e-4);
        double boxArea = Math.max(box.getWidth() * box.getHeight(), 1e-4);
        if (box.contains(cx, cy)) {
            return 2.0 + Math.min(overlap / blockArea, 1.0);
        }
        if (overlap > 0) {
            return 1.0 + Math.min(overlap / Math.min(blockArea, boxArea), 1.0);
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // Writing the new content stream
    // ------------------------------------------------------------------

    private static void writePageContents(PDDocument document, PDPage page, List<Object> tokens)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ContentStreamWriter writer = new ContentStreamWriter(buffer);
        writer.writeTokens(tokens);

        PDStream stream = new PDStream(document);
        OutputStream out = stream.createOutputStream(COSName.FLATE_DECODE);
        try {
            out.write(buffer.toByteArray());
        } finally {
            out.close();
        }
        page.setContents(stream);
    }
}
