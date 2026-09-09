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
                // Rotated text: anchor at the Ocr box centre. Pick the font size so the
                // rotated string just fits the box (handles 90° / 45° / any angle), and
                // skip the horizontal/vertical page-edge clamping, because the text is
                // no longer anchored left-aligned to the page's top-left corner.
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
     * Compute a font size so that the string, laid out locally (unrotated) and then
     * rotated by {@code angleDeg}, keeps the projections of its own rectangle inside
     * the OCR bounding box ({@code bbWidth} x {@code bbHeight}).
     *
     * <p>This is angle-agnostic: it fits an axis-aligned box containing the rotated
     * text, so it works for 90°, 45° and any other angle, without assuming which OCR
     * box axis is the reading direction.</p>
     *
     * <p>The returned {@link FontInfo#textWidth}/{@link FontInfo#textHeight} are the
     * <em>local, unrotated</em> laid-out extents, which is what center alignment needs.</p>
     */
    private static FontInfo fitRotatedFontSize(PDFont font, String text,
                                               float bbWidth, float bbHeight,
                                               double angleDeg) throws IOException {
        // Full angle (not reduced mod 90): this distinguishes 0° (reads along x)
        // from 90° (reads along y), which the projection formula below needs.
        double t = Math.toRadians(angleDeg);
        double ax = Math.abs(Math.cos(t));
        double ay = Math.abs(Math.sin(t));

        int fontSize = 17;
        float textWidth;
        float textHeight;
        do {
            fontSize--;
            textWidth = font.getStringWidth(text) / 1000 * fontSize;
            textHeight = font.getFontDescriptor().getFontBoundingBox().getHeight() / 1000 * fontSize;
            // The string is a rectangle of laid-out size (textWidth × textHeight).
            // Once rotated by the angle, its axis-aligned projections are:
            float spanX = (float)(textWidth * ax + textHeight * ay);
            float spanY = (float)(textWidth * ay + textHeight * ax);
            if (fontSize <= 1 || (spanX <= bbWidth && spanY <= bbHeight)) {
                break;
            }
        } while (true);

        FontInfo fi = new FontInfo();
        fi.fontSize = fontSize;
        fi.textHeight = textHeight;
        fi.textWidth = textWidth;
        return fi;
    }

    /**
     * Add a single text line rotated arbitrarily (e.g. 45° or 90°), anchored at the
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
     * baseline, so the baseline itself is drawn slightly below the box center. Tune
     * {@code BASELINE_DROP} (fraction of line height below the box center) to taste.
     */
    private static void addRotatedText(PDPageContentStream cs, TextLine line,
                                       float x, float y, double percent,
                                       FontInfo fi, PDFont font) throws IOException {
        // --- Rotation ---- -------------------------------------------------
        // "+angle°" turns the reading direction counter-clockwise in the upright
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
