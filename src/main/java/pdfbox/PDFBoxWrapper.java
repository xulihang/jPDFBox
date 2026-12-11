package pdfbox;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import anywheresoftware.b4a.BA.ShortName;
import anywheresoftware.b4a.BA.Version;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.Image;
import pdfbox.PDFTextStripperWithLocations;
import pdfbox.PDF2Image;

/**
 * PDFBOX
 */
@ShortName("PDFBox")
@Version(1.21f)
public class PDFBoxWrapper {
	public PDDocument document;
	public void Initialize(String filePath) throws IOException {
		document = PDDocument.load(new File(filePath));
	}
	
	public int GetNumberOfPages() {
		return document.getNumberOfPages();
	}
	
	public List<Image> GetImagesOfPages(int dpi) throws IOException{
		List<Image> fxImgs = new ArrayList<Image>();
		for (BufferedImage img : PDF2Image.RenderToImages(document, dpi)) {
			fxImgs.add(SwingFXUtils.toFXImage(img,null));
		}
		return fxImgs;
	}
	
	public List<Image> ExtractImagesOfOnePage(int pageIndex) throws IOException{		
		List<Image> fxImgs = new ArrayList<Image>();
		PDPage page = document.getPage(pageIndex);
		PDResources pdResources = page.getResources();
        for (COSName cosName:pdResources.getXObjectNames()){ 
	        if (cosName != null) {
	            PDXObject image = pdResources.getXObject(cosName);
	            if(image instanceof PDImageXObject){
	                PDImageXObject pdImage = (PDImageXObject)image;
	                BufferedImage imageStream = pdImage.getImage();
	                fxImgs.add(SwingFXUtils.toFXImage(imageStream,null));
	            }
	        }
        }
		return fxImgs;
	}

	public Image GetImageOfOnePage(int dpi, int pageIndex) throws IOException{		
		return SwingFXUtils.toFXImage(PDF2Image.RenderPageImage(document, dpi, pageIndex),null);
	}
	
	public List<String> GetLinesOfPages() throws IOException{
		List<String> textOfPages = PDFTextStripperWithLocations.extractLines(document);
        return textOfPages;
	}
	
	public String GetLinesOfOnePage(int pageNum) throws IOException{
		String text = PDFTextStripperWithLocations.extractLinesofOnePage(document, pageNum);
        return text;
	}	
	
	public List<String> GetWordsOfPages() throws IOException{
		List<String> wordsOfPages = PDFTextStripperWithLocations.extractWords(document);
        return wordsOfPages;
	}
	
	public String GetWordsOfOnePage(int pageNum) throws IOException{
		String words = PDFTextStripperWithLocations.extractWordsOfOnePage(document, pageNum);
        return words;
	}

	/**
	 * Reorders the text blocks of one page so that text extraction follows the
	 * order of the given text boxes.
	 *
	 * @param pageNum 1-based page number
	 * @param boxes text boxes in reading order. Accepted shapes: one
	 *              "left,top,width,height" string per box, a flat list of
	 *              numbers (four per box), or one array/list of four numbers
	 *              per box. Coordinates are normalized to the page size
	 *              (0..1), with the origin at the top-left corner of the page.
	 * @return number of text blocks matched to a box and reordered
	 */
	public int SortTextByBoxes(int pageNum, anywheresoftware.b4a.objects.collections.List boxes)
			throws IOException {
		return PDFTextSorter.sortPage(document, pageNum, unwrapBoxes(boxes), true);
	}

	/**
	 * Same as {@link #SortTextByBoxes(int, anywheresoftware.b4a.objects.collections.List)}
	 * but the box values are in page points instead of normalized fractions. The
	 * origin is still the top-left corner of the displayed page.
	 */
	public int SortTextByBoxesInPoints(int pageNum, anywheresoftware.b4a.objects.collections.List boxes)
			throws IOException {
		return PDFTextSorter.sortPage(document, pageNum, unwrapBoxes(boxes), false);
	}

	private static List<?> unwrapBoxes(anywheresoftware.b4a.objects.collections.List boxes) {
		if (boxes == null) {
			return new ArrayList<Object>();
		}
		Object object = boxes.getObject();
		if (object instanceof List) {
			return (List<?>) object;
		}
		return new ArrayList<Object>();
	}

	/**
	 * Lists the fonts used by the document, in page order, with the number of
	 * codes that are mapped and a hint about which reference font to look for.
	 * Use it to choose the referenceFontPaths passed to RepairGarbledText.
	 *
	 * @return a human readable, line separated summary
	 */
	public String GetFontReport() throws IOException {
		return FontLister.report(document);
	}

	/**
	 * Returns true when the document contains text that copies as garbage and
	 * should be processed with RepairGarbledText / RepairGarbledTextForce.
	 */
	public boolean NeedsGarbledTextRepair() throws IOException {
		return GarbledTextFixer.needsRepair(document);
	}

	/**
	 * Returns the distinct font names without the subset prefix, e.g.
	 * "FzBookMaker2DlFont2" or "SSJ-PK7482000150f-Identity-H", so the caller can
	 * match them against the font files they own.
	 */
	public List<String> GetEmbeddedFontNames() throws IOException {
		List<String> names = new ArrayList<String>();
		for (FontLister.Entry entry : FontLister.list(document)) {
			if (!names.contains(entry.getName())) {
				names.add(entry.getName());
			}
		}
		return names;
	}

	/**
	 * Repairs fonts whose text copies as garbage because they have no usable
	 * Unicode mapping. Glyphs are identified by matching their shapes against
	 * reference fonts, and the result is written back as ToUnicode maps. The
	 * visual appearance of the document is not changed.
	 *
	 * @param outputPath destination PDF file
	 * @param referenceFontPaths semicolon-separated list of font files or
	 *                           directories used for glyph matching. When
	 *                           empty, system fonts are used.
	 * @return a human readable repair report
	 */
	public String RepairGarbledText(String outputPath, String referenceFontPaths) throws IOException {
		return repairToFile(outputPath, referenceFontPaths, null, false);
	}

	/**
	 * Same as {@link #RepairGarbledText(String, String)} but also applies a
	 * correction dictionary produced from a previous report. This is the mode
	 * that gives the best result for a known document.
	 */
	public String RepairGarbledTextWithOverrides(String outputPath, String referenceFontPaths,
			String overridesPath) throws IOException {
		return repairToFile(outputPath, referenceFontPaths, overridesPath, false);
	}

	/**
	 * Rebuilds ToUnicode even for fonts that already contain a ToUnicode table.
	 * Use it for PDFs whose ToUnicode table exists but maps the glyphs to wrong
	 * characters.
	 */
	public String RepairGarbledTextForce(String outputPath, String referenceFontPaths) throws IOException {
		return repairToFile(outputPath, referenceFontPaths, null, true);
	}

	/** Force rebuild plus a correction dictionary. */
	public String RepairGarbledTextForceWithOverrides(String outputPath, String referenceFontPaths,
			String overridesPath) throws IOException {
		return repairToFile(outputPath, referenceFontPaths, overridesPath, true);
	}

	private String repairToFile(String outputPath, String referenceFontPaths,
			String overridesPath, boolean force) throws IOException {
		GarbledTextFixer.Options options = new GarbledTextFixer.Options();
		for (File font : GarbledTextFixer.parseFontPaths(referenceFontPaths)) {
			options.addReferenceFont(font);
		}
		if (overridesPath != null && !overridesPath.isEmpty()) {
			options.loadOverrides(new File(overridesPath));
		}
		options.setForceRepair(force);
		GarbledTextFixer.Result result = GarbledTextFixer.repair(document, options);
		document.save(outputPath);
		return result.toText();
	}

	public void Close() throws IOException{
		document.close();
	}
}
