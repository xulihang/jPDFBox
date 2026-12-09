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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSStream;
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
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.util.Matrix;

/**
 * Reorders the text blocks of a page in the content stream so that text
 * extraction (copy/paste, OCR pipeline, ...) reports them in the order of
 * caller supplied text boxes.
 *
 * <p>A text block is one {@code BT ... ET} sequence. Text is often nested inside
 * form XObjects (e.g. PDFs exported by design tools or Dynamsoft samples), so
 * the page content stream is scanned recursively through form XObjects.</p>
 *
 * <p>PDF does not require {@code q ... Q} and {@code BDC ... EMC} to nest
 * consistently, and real files interleave them. Moving raw token ranges would
 * therefore break the graphics state. Instead each moved block is replaced by a
 * self-contained snippet that restores the transformation matrix and the text /
 * colour / graphics state that were in effect where the block was drawn.
 * Unmatched blocks are left untouched.</p>
 *
 * <p>Boxes are matched to text blocks geometrically and in caller order.
 * Unmatched blocks keep their original relative order.</p>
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
     * @return number of text blocks that were matched to a box
     */
    public static int sortPage(PDDocument document, int pageNum, List<?> boxes, boolean normalized)
            throws IOException {
        List<String> boxStrings = normalizeBoxes(boxes);
        if (boxStrings.size() < 2) {
            return 0;
        }
        PDPage page = document.getPage(pageNum - 1);
        List<Rectangle2D.Float> targetBoxes = toUserBoxes(page, boxStrings, normalized);

        List<Scope> scopes = new ArrayList<Scope>();
        collectScopes(parsePage(page), new Matrix(), page.getResources(), page, null,
                new HashSet<COSBase>(), scopes);

        List<TextBlock> allBlocks = new ArrayList<TextBlock>();
        for (Scope scope : scopes) {
            allBlocks.addAll(scope.blocks);
        }
        if (allBlocks.size() < 2) {
            System.out.println("SortTextByBoxes: found " + allBlocks.size()
                    + " text block(s), nothing to do.");
            return 0;
        }

        int[] boxOfBlock = match(targetBoxes, allBlocks);
        int matched = 0;
        for (int b : boxOfBlock) {
            if (b >= 0) {
                matched++;
            }
        }
        if (matched < 2) {
            System.out.println("SortTextByBoxes: matched only " + matched + " of " + allBlocks.size()
                    + " text block(s), nothing to reorder.");
            printBlocks(page, scopes, boxOfBlock);
            return matched;
        }

        int appliedScopes = 0;
        int global = 0;
        for (Scope scope : scopes) {
            int count = scope.blocks.size();
            if (count == 0) {
                continue;
            }
            int[] local = new int[count];
            boolean any = false;
            for (int i = 0; i < count; i++) {
                local[i] = boxOfBlock[global + i];
                if (local[i] >= 0) {
                    any = true;
                }
            }
            if (!any) {
                global += count;
                continue;
            }
            List<Object> reordered = reorderTokens(scope.tokens, scope.blocks, local);
            if (scope.page != null) {
                writePageContents(document, scope.page, reordered);
            } else {
                writeStreamContents(scope.formStream, reordered);
            }
            appliedScopes++;
            for (int i = 0; i < count; i++) {
                TextBlock block = scope.blocks.get(i);
                System.out.println("  " + (scope.page != null ? "page" : "form") + " slot " + i
                        + (local[i] >= 0 ? " <- box " + local[i] : " (unchanged)")
                        + " bbox=" + formatBox(page, block) + " \"" + block.text + "\"");
            }
            global += count;
        }

        System.out.println("SortTextByBoxes: reordered " + matched + " of " + allBlocks.size()
                + " text block(s) in " + appliedScopes + " scope(s) on page " + pageNum + ".");
        return matched;
    }

    // ------------------------------------------------------------------
    // Scopes: page content and (nested) form XObjects
    // ------------------------------------------------------------------

    private static final class Scope {
        final List<Object> tokens;
        final List<TextBlock> blocks;
        final Matrix baseCtm;
        final PDResources resources;
        final PDPage page;
        final COSStream formStream;

        Scope(List<Object> tokens, List<TextBlock> blocks, Matrix baseCtm, PDResources resources,
              PDPage page, COSStream formStream) {
            this.tokens = tokens;
            this.blocks = blocks;
            this.baseCtm = baseCtm;
            this.resources = resources;
            this.page = page;
            this.formStream = formStream;
        }
    }

    private static List<Object> parsePage(PDPage page) throws IOException {
        PDFStreamParser parser = new PDFStreamParser(page);
        parser.parse();
        List<Object> tokens = new ArrayList<Object>(parser.getTokens());
        parser.close();
        return tokens;
    }

    private static List<Object> parseStream(COSStream stream) throws IOException {
        PDFStreamParser parser = new PDFStreamParser(stream);
        parser.parse();
        List<Object> tokens = new ArrayList<Object>(parser.getTokens());
        parser.close();
        return tokens;
    }

    private static void collectScopes(List<Object> tokens, Matrix baseCtm, PDResources resources,
                                      PDPage page, COSStream formStream,
                                      Set<COSBase> visitedForms, List<Scope> out) throws IOException {
        out.add(new Scope(tokens, measure(tokens, baseCtm, resources), baseCtm, resources, page, formStream));

        Matrix ctm = baseCtm.clone();
        Deque<Matrix> ctmStack = new ArrayDeque<Matrix>();
        for (int i = 0; i < tokens.size(); i++) {
            Object token = tokens.get(i);
            if (!(token instanceof Operator)) {
                continue;
            }
            String name = ((Operator) token).getName();
            if ("q".equals(name)) {
                ctmStack.push(ctm.clone());
            } else if ("Q".equals(name)) {
                if (!ctmStack.isEmpty()) {
                    ctm = ctmStack.pop();
                }
            } else if ("cm".equals(name)) {
                List<COSBase> operands = operandsBefore(tokens, i);
                if (operands.size() >= 6) {
                    ctm.concatenate(new Matrix(number(operands, 0), number(operands, 1),
                            number(operands, 2), number(operands, 3), number(operands, 4),
                            number(operands, 5)));
                }
            } else if ("Do".equals(name) && resources != null) {
                List<COSBase> operands = operandsBefore(tokens, i);
                if (operands.size() != 1 || !(operands.get(0) instanceof COSName)) {
                    continue;
                }
                PDXObject xobject;
                try {
                    xobject = resources.getXObject((COSName) operands.get(0));
                } catch (IOException e) {
                    continue;
                }
                if (!(xobject instanceof PDFormXObject)) {
                    continue;
                }
                PDFormXObject form = (PDFormXObject) xobject;
                COSStream stream = form.getCOSObject();
                if (!visitedForms.add(stream)) {
                    continue;
                }
                Matrix formCtm = ctm.clone();
                try {
                    formCtm.concatenate(form.getMatrix());
                } catch (RuntimeException e) {
                    // no /Matrix: identity
                }
                PDResources formResources = form.getResources() != null
                        ? form.getResources() : resources;
                collectScopes(parseStream(stream), formCtm, formResources, null, stream,
                        visitedForms, out);
            }
        }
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

    private static float number(List<COSBase> operands, int index) {
        if (index >= operands.size() || !(operands.get(index) instanceof COSNumber)) {
            return 0f;
        }
        return ((COSNumber) operands.get(index)).floatValue();
    }

    // ------------------------------------------------------------------
    // Text blocks and text state
    // ------------------------------------------------------------------

    private static final class TextBlock {
        final float[] bbox = { Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
        final StringBuilder text = new StringBuilder();
        boolean hasText;
        int start;
        int end;
        Matrix ctm;
        State state;

        void add(float x0, float y0, float x1, float y1) {
            bbox[0] = Math.min(bbox[0], Math.min(x0, x1));
            bbox[1] = Math.min(bbox[1], Math.min(y0, y1));
            bbox[2] = Math.max(bbox[2], Math.max(x0, x1));
            bbox[3] = Math.max(bbox[3], Math.max(y0, y1));
            hasText = true;
        }
    }

    /** Graphics + text state snapshot (the subset that affects text rendering). */
    private static final class State {
        PDFont font;
        COSName fontName;
        float fontSize;
        float charSpacing;
        float wordSpacing;
        float horizontalScaling = 1f;
        float horizontalScalingPercent = 100f;
        float leading;
        float rise;
        int renderMode;
        float lineWidth = 1f;
        boolean lineWidthSet;
        List<Object> fill;
        List<Object> fillCs;
        List<Object> stroke;
        List<Object> strokeCs;
        List<Object> extGState;

        State copy() {
            State s = new State();
            s.font = font;
            s.fontName = fontName;
            s.fontSize = fontSize;
            s.charSpacing = charSpacing;
            s.wordSpacing = wordSpacing;
            s.horizontalScaling = horizontalScaling;
            s.horizontalScalingPercent = horizontalScalingPercent;
            s.leading = leading;
            s.rise = rise;
            s.renderMode = renderMode;
            s.lineWidth = lineWidth;
            s.lineWidthSet = lineWidthSet;
            s.fill = fill;
            s.fillCs = fillCs;
            s.stroke = stroke;
            s.strokeCs = strokeCs;
            s.extGState = extGState;
            return s;
        }

        /** Appends the operators that restore this state inside a q ... Q wrapper. */
        void appendTo(List<Object> out) {
            if (fill != null) {
                out.addAll(fill);
            }
            if (stroke != null) {
                out.addAll(stroke);
            }
            if (extGState != null) {
                out.addAll(extGState);
            }
            if (lineWidthSet) {
                out.add(new COSFloat(lineWidth));
                out.add(Operator.getOperator("w"));
            }
            out.add(new COSFloat(charSpacing));
            out.add(Operator.getOperator("Tc"));
            out.add(new COSFloat(wordSpacing));
            out.add(Operator.getOperator("Tw"));
            out.add(new COSFloat(horizontalScalingPercent));
            out.add(Operator.getOperator("Tz"));
            out.add(new COSFloat(leading));
            out.add(Operator.getOperator("TL"));
            out.add(COSInteger.get(renderMode));
            out.add(Operator.getOperator("Tr"));
            out.add(new COSFloat(rise));
            out.add(Operator.getOperator("Ts"));
            if (fontName != null) {
                out.add(fontName);
                out.add(new COSFloat(fontSize));
                out.add(Operator.getOperator("Tf"));
            }
        }
    }

    private static List<TextBlock> measure(List<Object> tokens, Matrix baseCtm, PDResources resources) {
        List<TextBlock> blocks = new ArrayList<TextBlock>();
        TextState state = new TextState(resources, baseCtm);
        TextBlock current = null;
        for (int i = 0; i < tokens.size(); i++) {
            Object token = tokens.get(i);
            if (token instanceof Operator) {
                String name = ((Operator) token).getName();
                if ("BT".equals(name)) {
                    current = new TextBlock();
                    current.start = i;
                    current.ctm = state.ctm.clone();
                    current.state = state.state.copy();
                    blocks.add(current);
                } else if ("ET".equals(name) && current != null) {
                    current.end = i + 1;
                    current = null;
                }
            }
            state.processToken(tokens, i, current);
        }
        for (TextBlock block : blocks) {
            if (block.end == 0) {
                block.end = tokens.size();
            }
        }
        return blocks;
    }

    /** Replays a content stream to compute glyph boxes and capture state. */
    private static final class TextState {
        final PDResources resources;
        State state = new State();
        final Deque<State> stateStack = new ArrayDeque<State>();
        Matrix ctm;
        final Deque<Matrix> ctmStack = new ArrayDeque<Matrix>();
        Matrix tm = new Matrix();
        Matrix tlm = new Matrix();

        TextState(PDResources resources, Matrix baseCtm) {
            this.resources = resources;
            this.ctm = baseCtm.clone();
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
                stateStack.push(state.copy());
            } else if ("Q".equals(name)) {
                if (!ctmStack.isEmpty()) {
                    ctm = ctmStack.pop();
                }
                if (!stateStack.isEmpty()) {
                    state = stateStack.pop();
                }
            } else if ("cm".equals(name)) {
                if (operands.size() >= 6) {
                    ctm.concatenate(new Matrix(number(operands, 0), number(operands, 1),
                            number(operands, 2), number(operands, 3), number(operands, 4),
                            number(operands, 5)));
                }
            } else if ("BT".equals(name)) {
                tm = new Matrix();
                tlm = new Matrix();
            } else if ("w".equals(name)) {
                state.lineWidth = number(operands, 0);
                state.lineWidthSet = true;
            } else if ("g".equals(name) || "rg".equals(name) || "k".equals(name)) {
                state.fill = raw(operands, token);
                state.fillCs = null;
            } else if ("cs".equals(name)) {
                state.fillCs = raw(operands, token);
            } else if ("sc".equals(name) || "scn".equals(name)) {
                state.fill = join(state.fillCs, raw(operands, token));
            } else if ("G".equals(name) || "RG".equals(name) || "K".equals(name)) {
                state.stroke = raw(operands, token);
                state.strokeCs = null;
            } else if ("CS".equals(name)) {
                state.strokeCs = raw(operands, token);
            } else if ("SC".equals(name) || "SCN".equals(name)) {
                state.stroke = join(state.strokeCs, raw(operands, token));
            } else if ("gs".equals(name)) {
                state.extGState = raw(operands, token);
            } else if ("Tf".equals(name)) {
                state.fontSize = number(operands, 1);
                if (!operands.isEmpty() && operands.get(0) instanceof COSName) {
                    state.fontName = (COSName) operands.get(0);
                    if (resources != null) {
                        try {
                            state.font = resources.getFont(state.fontName);
                        } catch (IOException e) {
                            state.font = null;
                        }
                    }
                }
            } else if ("Tc".equals(name)) {
                state.charSpacing = number(operands, 0);
            } else if ("Tw".equals(name)) {
                state.wordSpacing = number(operands, 0);
            } else if ("Tz".equals(name)) {
                state.horizontalScalingPercent = number(operands, 0);
                state.horizontalScaling = state.horizontalScalingPercent / 100f;
            } else if ("TL".equals(name)) {
                state.leading = number(operands, 0);
            } else if ("Tr".equals(name)) {
                state.renderMode = (int) number(operands, 0);
            } else if ("Ts".equals(name)) {
                state.rise = number(operands, 0);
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
                    state.leading = -ty;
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
                state.wordSpacing = number(operands, 0);
                state.charSpacing = number(operands, 1);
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

        private static List<Object> raw(List<COSBase> operands, Object operator) {
            List<Object> tokens = new ArrayList<Object>(operands.size() + 1);
            tokens.addAll(operands);
            tokens.add(operator);
            return tokens;
        }

        private static List<Object> join(List<Object> first, List<Object> second) {
            if (first == null) {
                return second;
            }
            List<Object> tokens = new ArrayList<Object>(first.size() + second.size());
            tokens.addAll(first);
            tokens.addAll(second);
            return tokens;
        }

        private void nextLine() {
            tlm.translate(0, -state.leading);
            tm = tlm.clone();
        }

        private void showArray(COSArray array, TextBlock block) {
            float offset = 0f;
            for (int i = 0; i < array.size(); i++) {
                COSBase element = array.getObject(i);
                if (element instanceof COSString) {
                    offset = showRun((COSString) element, offset, block);
                } else if (element instanceof COSNumber) {
                    offset -= ((COSNumber) element).floatValue() / 1000f
                            * state.fontSize * state.horizontalScaling;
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
            PDFont font = state.font;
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
                float width = 0.5f * state.fontSize;
                if (font != null) {
                    try {
                        width = font.getWidth(code) / 1000f * state.fontSize;
                    } catch (IOException e) {
                        // keep the fallback width
                    }
                }
                float advance = (width + state.charSpacing
                        + (code == 32 ? state.wordSpacing : 0f)) * state.horizontalScaling;
                if (block != null) {
                    addGlyphBox(block, position, offset, offset + width * state.horizontalScaling,
                            ascent, descent);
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
            float y0 = state.rise + descent * state.fontSize;
            float y1 = state.rise + ascent * state.fontSize;
            Point2D.Float a = position.transformPoint(x0, y0);
            Point2D.Float b = position.transformPoint(x1, y0);
            Point2D.Float c = position.transformPoint(x0, y1);
            Point2D.Float d = position.transformPoint(x1, y1);
            block.add(a.x, a.y, b.x, b.y);
            block.add(c.x, c.y, d.x, d.y);
        }
    }

    // ------------------------------------------------------------------
    // Reordering
    // ------------------------------------------------------------------

    /**
     * Replaces every block by a self-contained q ... Q snippet holding the block
     * that should now be at that slot. Unmoved blocks are copied verbatim.
     */
    private static List<Object> reorderTokens(List<Object> tokens, List<TextBlock> blocks,
                                              int[] boxOfBlock) {
        List<Integer> matched = new ArrayList<Integer>();
        for (int i = 0; i < blocks.size(); i++) {
            if (boxOfBlock[i] >= 0) {
                matched.add(i);
            }
        }
        Collections.sort(matched, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Integer.compare(boxOfBlock[a], boxOfBlock[b]);
            }
        });
        TextBlock[] newOrder = new TextBlock[blocks.size()];
        int next = 0;
        for (int i = 0; i < blocks.size(); i++) {
            if (boxOfBlock[i] >= 0) {
                newOrder[i] = blocks.get(matched.get(next++));
            } else {
                newOrder[i] = blocks.get(i);
            }
        }

        List<Object> out = new ArrayList<Object>(tokens.size() + blocks.size() * 16);
        int cursor = 0;
        for (int slot = 0; slot < blocks.size(); slot++) {
            TextBlock original = blocks.get(slot);
            while (cursor < original.start) {
                out.add(tokens.get(cursor++));
            }
            TextBlock source = newOrder[slot];
            if (source == original) {
                for (int t = original.start; t < original.end; t++) {
                    out.add(tokens.get(t));
                }
            } else {
                appendBlockSnippet(out, tokens, source, original.ctm);
            }
            cursor = original.end;
        }
        while (cursor < tokens.size()) {
            out.add(tokens.get(cursor++));
        }
        return out;
    }

    private static void appendBlockSnippet(List<Object> out, List<Object> tokens,
                                           TextBlock block, Matrix slotCtm) {
        out.add(Operator.getOperator("q"));
        // A cm operator applies its matrix as M * CTM, so to end up with the
        // source CTM: M = sourceCtm * inverse(slotCtm).
        Matrix compensation = block.ctm.multiply(invert(slotCtm));
        out.add(new COSFloat(compensation.getValue(0, 0)));
        out.add(new COSFloat(compensation.getValue(0, 1)));
        out.add(new COSFloat(compensation.getValue(1, 0)));
        out.add(new COSFloat(compensation.getValue(1, 1)));
        out.add(new COSFloat(compensation.getValue(2, 0)));
        out.add(new COSFloat(compensation.getValue(2, 1)));
        out.add(Operator.getOperator("cm"));
        block.state.appendTo(out);
        for (int t = block.start; t < block.end; t++) {
            out.add(tokens.get(t));
        }
        out.add(Operator.getOperator("Q"));
    }

    /** Inverse of the affine matrix represented by {@code m}. */
    private static Matrix invert(Matrix m) {
        float a = m.getValue(0, 0);
        float b = m.getValue(0, 1);
        float c = m.getValue(1, 0);
        float d = m.getValue(1, 1);
        float e = m.getValue(2, 0);
        float f = m.getValue(2, 1);
        float det = a * d - b * c;
        if (Math.abs(det) < 1e-9f) {
            return new Matrix();
        }
        float ia = d / det;
        float ib = -b / det;
        float ic = -c / det;
        float id = a / det;
        float ie = (c * f - d * e) / det;
        float iff = (b * e - a * f) / det;
        return new Matrix(ia, ib, ic, id, ie, iff);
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
     * Accepts the box list in the shapes callers actually use:
     * <ul>
     * <li>one "left,top,width,height" string per box,</li>
     * <li>a flat list of numbers, four per box,</li>
     * <li>one array or list of four numbers per box.</li>
     * </ul>
     */
    private static List<String> normalizeBoxes(List<?> items) {
        List<String> result = new ArrayList<String>();
        if (items == null) {
            return result;
        }
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            Float single = singleNumber(item);
            if (single != null) {
                if (i + 3 < items.size()) {
                    Float b = singleNumber(items.get(i + 1));
                    Float c = singleNumber(items.get(i + 2));
                    Float d = singleNumber(items.get(i + 3));
                    if (b != null && c != null && d != null) {
                        result.add(single + "," + b + "," + c + "," + d);
                        i += 3;
                    }
                }
                continue;
            }
            float[] four = fourNumbers(item);
            if (four != null) {
                result.add(four[0] + "," + four[1] + "," + four[2] + "," + four[3]);
            } else if (item instanceof String && parseBox((String) item) != null) {
                result.add((String) item);
            } else if (item != null) {
                System.out.println("SortTextByBoxes: ignoring box entry: " + item);
            }
        }
        return result;
    }

    private static Float singleNumber(Object item) {
        if (item instanceof Number) {
            return ((Number) item).floatValue();
        }
        if (item instanceof String) {
            try {
                return Float.parseFloat(((String) item).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static float[] fourNumbers(Object item) {
        if (item == null) {
            return null;
        }
        if (item.getClass().isArray() && java.lang.reflect.Array.getLength(item) == 4) {
            float[] values = new float[4];
            for (int i = 0; i < 4; i++) {
                Float number = singleNumber(java.lang.reflect.Array.get(item, i));
                if (number == null) {
                    return null;
                }
                values[i] = number;
            }
            return values;
        }
        if (item instanceof List && ((List<?>) item).size() == 4) {
            List<?> list = (List<?>) item;
            float[] values = new float[4];
            for (int i = 0; i < 4; i++) {
                Float number = singleNumber(list.get(i));
                if (number == null) {
                    return null;
                }
                values[i] = number;
            }
            return values;
        }
        return null;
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

    private static Point2D.Float userToDisplay(float x, float y, PDRectangle frame, int rotation) {
        float w = frame.getWidth();
        float h = frame.getHeight();
        float llx = frame.getLowerLeftX();
        float lly = frame.getLowerLeftY();
        switch (rotation) {
            case 90:
                return new Point2D.Float(y - lly, x - llx);
            case 180:
                return new Point2D.Float(llx + w - x, y - lly);
            case 270:
                return new Point2D.Float(lly + h - y, llx + w - x);
            default:
                return new Point2D.Float(x - llx, lly + h - y);
        }
    }

    private static String formatBox(PDPage page, TextBlock block) {
        PDRectangle frame = page.getCropBox();
        int rotation = ((page.getRotation() % 360) + 360) % 360;
        float width = (rotation == 90 || rotation == 270) ? frame.getHeight() : frame.getWidth();
        float height = (rotation == 90 || rotation == 270) ? frame.getWidth() : frame.getHeight();
        Point2D.Float p1 = userToDisplay(block.bbox[0], block.bbox[1], frame, rotation);
        Point2D.Float p2 = userToDisplay(block.bbox[2], block.bbox[3], frame, rotation);
        float left = Math.min(p1.x, p2.x) / width;
        float top = Math.min(p1.y, p2.y) / height;
        float w = Math.abs(p2.x - p1.x) / width;
        float h = Math.abs(p2.y - p1.y) / height;
        return String.format("[%.4f, %.4f, %.4f, %.4f]", left, top, w, h);
    }

    private static void printBlocks(PDPage page, List<Scope> scopes, int[] boxOfBlock) {
        int index = 0;
        for (Scope scope : scopes) {
            for (TextBlock block : scope.blocks) {
                System.out.println("  " + (scope.page != null ? "page" : "form") + " block "
                        + index + " bbox=" + formatBox(page, block) + " \"" + block.text + "\""
                        + (boxOfBlock[index] >= 0 ? " -> box " + boxOfBlock[index] : " -> unmatched"));
                index++;
            }
        }
    }

    /**
     * Returns for every text block the index of the box it matched, or -1.
     * Each box and each block is used at most once.
     */
    private static int[] match(List<Rectangle2D.Float> boxes, List<TextBlock> blocks) {
        int[] boxOfBlock = new int[blocks.size()];
        for (int i = 0; i < boxOfBlock.length; i++) {
            boxOfBlock[i] = -1;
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
                boxOfBlock[g] = b;
            }
        }
        return boxOfBlock;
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
    // Writing back
    // ------------------------------------------------------------------

    private static byte[] serialize(List<Object> tokens) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ContentStreamWriter writer = new ContentStreamWriter(buffer);
        writer.writeTokens(tokens);
        return buffer.toByteArray();
    }

    private static void writePageContents(PDDocument document, PDPage page, List<Object> tokens)
            throws IOException {
        PDStream stream = new PDStream(document);
        OutputStream out = stream.createOutputStream(COSName.FLATE_DECODE);
        try {
            out.write(serialize(tokens));
        } finally {
            out.close();
        }
        page.setContents(stream);
    }

    private static void writeStreamContents(COSStream stream, List<Object> tokens) throws IOException {
        OutputStream out = stream.createOutputStream(COSName.FLATE_DECODE);
        try {
            out.write(serialize(tokens));
        } finally {
            out.close();
        }
    }
}
