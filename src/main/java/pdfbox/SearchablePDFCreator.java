package pdfbox;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;


public class SearchablePDFCreator {

    public static PDFont loadFont(PDDocument doc, String path) throws IOException {
        PDFont font = PDType0Font.load(doc, new File(path));
        return font;
    }

    /**
     * Add text overlay to an existing PDF page
     * @param contentStream - PDF content stream
     * @param result - OCR result
     * @param pageHeight - Height of the image
     * @param page - PDPage
     */
    public static void addTextOverlay(PDPageContentStream contentStream,OCRResult result, double pageHeight, PDPage page) throws IOException {
        addTextOverlay(contentStream,result,pageHeight,page,PDType1Font.TIMES_ROMAN);
    }
    /**
     * Add text overlay to an existing PDF page
     * @param contentStream - PDF content stream
     * @param result - OCR result
     * @param pageHeight - Height of the image
     * @param page - PDPage
     * @param pdFont - Specify a font for evaluation of the position
     */
    public static void addTextOverlay(PDPageContentStream contentStream,OCRResult result, double pageHeight, PDPage page, PDFont pdFont) throws IOException {
        addTextOverlay(contentStream,result,pageHeight,page,pdFont,1.0,false);
    }
    /**
     * Add text overlay to an existing PDF page
     * @param contentStream - PDF content stream
     * @param result - OCR result
     * @param pageHeight - Height of the image
     * @param page - PDPage
     * @param pdFont - Specify a font for evaluation of the position
     * @param percent - image's height / page's height
     */
    public static void addTextOverlay(PDPageContentStream contentStream,OCRResult result, double pageHeight, PDPage page, PDFont pdFont,double percent,boolean displayText) throws IOException {
        PDFont font = pdFont;
        contentStream.setFont(font, 16);
        float pageWidth = page.getMediaBox().getWidth();
        float pageHeightPdf = page.getMediaBox().getHeight();
        if (displayText) {
            contentStream.setRenderingMode(RenderingMode.FILL);
        }else{
            contentStream.setRenderingMode(RenderingMode.NEITHER);
        }

        for (int i = 0; i <result.lines.size() ; i++) {
            TextLine line = result.lines.get(i);
            boolean rotated = Math.abs(line.angle) >= 0.01;
            float x;
            float y;
            FontInfo fi;
            if (!rotated) {
                // 0: horizontal text keep the exact original sizing & placement
                fi = calculateFontSize(font, line.text, (float) (line.width * percent), (float) (line.height * percent));
                x = (float)(line.left * percent);
                y = (float)((pageHeight - line.top - line.height) * percent);

                if (x < 0) x = 0;

                float maxWidth = pageWidth - x;
                if (fi.textWidth > maxWidth) {
                    System.out.println("Adjusted font size to fit width. Previous size: " + fi.fontSize);
                    fi.fontSize = (int)(fi.fontSize * (maxWidth / fi.textWidth));
                    System.out.println("Adjusted font size to fit width. Adjusted size: " + fi.fontSize);
                    fi.textWidth = font.getStringWidth(line.text)/1000 * fi.fontSize;
                }

                if (y < 0) y = 0;

                if (y + fi.textHeight > pageHeightPdf) {
                    y = pageHeightPdf - fi.textHeight;
                }

                contentStream.beginText();
                contentStream.setFont(font, fi.fontSize);
                contentStream.newLineAtOffset(x, y);
                contentStream.showText(line.text);
                contentStream.endText();
            } else {
                // Rotated text: anchor at the OCR box center. The font size below grows
                // so the rotated string fills the box (see fitRotatedFontSize). The
                // page-edge clamps are skipped: centering already keeps it on the page.
                fi = fitRotatedFontSize(font, line.text,
                        (float) line.width * (float) percent,
                        (float) line.height * (float) percent,
                        line.angle);
                // Compute the "top-left" in the same way as the horizontal branch so both
                // share one coordinate source; addRotatedText re-derives the centre from it
                // (y is already flipped into the PDF page's y-up space).
                x = (float)(line.left * percent);
                y = (float)((pageHeight - line.top - line.height) * percent);

                contentStream.beginText();
                contentStream.setFont(font, fi.fontSize);
                addRotatedText(contentStream, line, x, y, percent, fi, font);
                contentStream.endText();
            }
        }
    }

    /**
     * Compute the font size for a rotated OCR line so the text <em>fills</em> the box
     * rather than merely fitting inside it.
     *
     * <p>Coordinate model (per how OCR reports rotated words): {@code bbWidth} runs
     * along the string in its own reading frame and {@code bbHeight} is the glyph
     * thickness - regardless of the display angle. So the <em>laid out string length</em>
     * {@code textWidth} must be pushed to fill {@code bbWidth}, and the <em>glyph
     * height</em> {@code textHeight} merely has to stay within {@code bbHeight}. The
     * display rotation in {@code angleDeg} affects only orientation on the page, not
     * which box side is the reading length - so sizing ignores the angle.</p>
     *
     * <p>For a 90 degree line that is exactly what you asked: the OCR {@code width} (here the
     * reading/long side of the box) becomes the visible vertical height after rotation,
     * and growing the font until the string length fills it makes vertical text fill the
     * tall region. The earlier version sized off paper-axis projections (or shrank only
     * from 17), which under-filled tall vertical boxes.</p>
     */
    private static FontInfo fitRotatedFontSize(PDFont font, String text,
                                               float bbWidth, float bbHeight,
                                               double angleDeg) throws IOException {
        // angleDeg is intentionally unused: per the model in the Javadoc, sizing fills
        // the reading-axis length (bbWidth) and rotation only affects orientation in
        // addRotatedText, not which box side is the length.

        // Grow until the laid length nears the box length or the glyph height would
        // exceed the box thickness. Small step so the returned size isn't over-shot.
        float best = 1, bestW = 0, bestH = 0;
        for (float f = 1f; f <= 500f; ) {
            float tw = font.getStringWidth(text) / 1000f * f;
            float th = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000f * f;
            // Fill the length; keep the thickness in the box.
            if (tw > bbWidth + 0.5f || th > bbHeight + 0.5f) {
                break;
            }
            best = f; bestW = tw; bestH = th;
            f += 0.5f;
        }

        FontInfo fi = new FontInfo();
        fi.fontSize   = Math.max((int) best, 1);
        fi.textWidth  = Math.max(bestW, 1);
        fi.textHeight = Math.max(bestH, 1);
        return fi;
    }

    /**
     * Add a single text line rotated arbitrarily (e.g. 45 or 90), anchored at the
     * center of its OCR bounding box.
     *
     * <p>In the text's local frame the baseline start is the origin and glyphs are
     * laid out along +x. We pick the local point that is the string's longitudinal
     * middle on the baseline, {@code Lc = (textWidth/2, 0)}. The full placement is
     *
     * <pre>
     *   page = Pc + Rot(angle) * (local - Lc)
     * </pre>
     *
     * i.e. rotate about the local middle and translate that middle onto the box
     * center {@code Pc = (cx, cy)}. Written as a PDF text matrix
     * {@code cosTh,sinTh,-sinTh,cosTh,e,f} (a y-up CCW rotation) this gives:
     * {@code (e,f) = Pc - Rot * Lc}.
     *
     * <p>Vertical alignment to the OCR box is approximate: glyphs rise above the
     * baseline, so the baseline is drawn a little below the box center. The factor
     * {@code 0.28 * textHeight} used below is a rough drop tuned against the font;
     * adjust it when the vertical fill looks off-center.
     */
    private static void addRotatedText(PDPageContentStream cs, TextLine line,
                                       float x, float y, double percent,
                                       FontInfo fi, PDFont font) throws IOException {
        // --- Rotation ---- -------------------------------------------------
        // "+angle" turns the reading direction counter-clockwise in the upright
        // page. If OCR reports the angle clockwise (as measured in its y-down
        // image frame), negate here:
        double theta = Math.toRadians(line.angle);
        float sinTh = (float) Math.sin(theta);
        float cosTh = (float) Math.cos(theta);

        // --- Bounding box center in final page coordinates ------------------
        float cx = x + (float) (line.width  * percent / 2.0);
        // OCR `top` points to the box top; after the y-flip `y` is the box bottom.
        float cy = y + (float) (line.height * percent / 2.0);

        // --- Local middle point to pivot about ------------------------------
        float halfW = fi.textWidth / 2f;      // longitudinal middle of the string
        float drop = fi.textHeight * 0.28f;   // baseline sits ~28% of cap below top
        float Lcx = halfW;
        float Lcy = -drop;                    // positive up in PDF text space

        // Apply page = Pc + Rot * (local - Lc), i.e. pivot the string middle Lc
        // onto the box center Pc:  T = Pc - Rot * Lc.
        float e = cx - (cosTh * Lcx - sinTh * Lcy);
        float f = cy - (sinTh * Lcx + cosTh * Lcy);

        cs.setTextMatrix(cosTh, sinTh, -sinTh, cosTh, e, f);
        cs.showText(line.text);
    }

    private static FontInfo calculateFontSize(PDFont font, String text, float bbWidth, float bbHeight) throws IOException {
        int fontSize = 17;
        float textWidth = font.getStringWidth(text) / 1000 * fontSize;
        float textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;

        if(textWidth > bbWidth){
            while(textWidth > bbWidth){
                fontSize -= 1;
                textWidth = font.getStringWidth(text) / 1000 * fontSize;
                textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;
            }
        }
        else if(textWidth < bbWidth){
            while(textWidth < bbWidth){
                fontSize += 1;
                textWidth = font.getStringWidth(text) / 1000 * fontSize;
                textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;
            }
        }

        FontInfo fi = new FontInfo();
        fi.fontSize = fontSize;
        fi.textHeight = textHeight;
        fi.textWidth = textWidth;

        return fi;
    }

}
