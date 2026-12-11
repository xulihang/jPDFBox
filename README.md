# jPDFBox

A PDFBox wrapper for **B4J**, and the PDF library used by **ImageTrans**.

It handles the PDF side of an image-translation pipeline: rendering pages,
reading text with coordinates, fixing copy/paste order, exporting searchable
PDFs, and repairing PDFs whose text copies as garbage (方正书版 / FzBookMaker
files) without OCR.

> 一个用于 B4J 的 PDFBox 封装，也是 ImageTrans 的 PDF 处理库。覆盖 PDF 渲染、
> 带坐标的文本提取、复制顺序修正、可搜索 PDF 导出，以及不依赖 OCR 的 PDF
> 乱码修复。

---

## Features

| Feature | Class / Method |
| --- | --- |
| Render pages / extract images | `PDFBox.GetImagesOfPages`, `GetImageOfOnePage`, `ExtractImagesOfOnePage`, `PDF2Image` |
| Text with coordinates | `PDFBox.GetLinesOfPages`, `GetWordsOfPages`, `PDFTextStripperWithLocations` |
| Reorder text for copy/paste | `PDFBox.SortTextByBoxes`, `SortTextByBoxesInPoints`, `PDFTextSorter` |
| Searchable PDF text layer | `SearchablePDFCreator`, `OCRResult`, `TextLine` |
| Font report and reference-font hints | `PDFBox.GetFontReport`, `GetEmbeddedFontNames`, `FontLister`, `ReferenceFonts` |
| Garbled text detection | `PDFBox.NeedsGarbledTextRepair`, `GarbledTextFixer.needsRepair` |
| Garbled text repair | `PDFBox.RepairGarbledText*`, `GarbledTextFixer`, `GlyphReferenceIndex` |
| Arabic shaping | `ArabicShaperFull` |

## Requirements

* Java 11 or newer (tested with JDK 11; some code uses Java 9+ APIs).
* Apache PDFBox 2.0.31:
  * `libs/pdfbox-2.0.31.jar`
  * `libs/fontbox-2.0.31.jar`
  * `commons-logging` (runtime dependency of PDFBox)
* B4J only: `jCore.jar` from the B4J installation, plus JavaFX (bundled with B4J)
  for `javafx.scene.image.Image`.

> 源码保持 **ASCII-only**。B4J 在中文 Windows 下可能用 GBK 编译，源文件里出现
> 中文注释或中文常量会导致编译失败。需要中文字符串时使用 `\uXXXX` 转义。

## Build

### Plain Java library (used by ImageTrans)

```bash
# Library classes (no B4J dependency)
javac -encoding UTF-8 \
  -cp "libs/pdfbox-2.0.31.jar;libs/fontbox-2.0.31.jar;commons-logging-1.2.jar" \
  -d build/classes \
  src/main/java/pdfbox/GarbledTextFixer.java \
  src/main/java/pdfbox/GlyphReferenceIndex.java \
  src/main/java/pdfbox/FontLister.java \
  src/main/java/pdfbox/ReferenceFonts.java \
  src/main/java/pdfbox/PDFTextSorter.java \
  src/main/java/pdfbox/PDFTextStripperWithLocations.java \
  src/main/java/pdfbox/PDF2Image.java \
  src/main/java/pdfbox/SearchablePDFCreator.java \
  src/main/java/pdfbox/ArabicShaperFull.java \
  src/main/java/pdfbox/OCRResult.java \
  src/main/java/pdfbox/TextLine.java \
  src/main/java/pdfbox/FontInfo.java
```

The B4J wrapper (`PDFBoxWrapper.java`) additionally needs `jCore.jar` from the
B4J installation and JavaFX. Compile it against those jars, then package all
classes into the library jar.

Maven coordinates (see `pom.xml`):

```xml
<dependency>
  <groupId>org.xulihang.imagetrans</groupId>
  <artifactId>pdfbox</artifactId>
  <version>0.0.1</version>
</dependency>
```

PDFBox and fontbox are provided by the consuming application (ImageTrans).
If the minimal `pom.xml` cannot be built directly with your Maven/JDK
combination, use the `javac` command above and install the resulting jar.

### B4J library

1. Add `libs/pdfbox-2.0.31.jar`, `libs/fontbox-2.0.31.jar` and
   `jCore.jar` to the B4J library project.
2. Compile the sources and package the classes into a jar placed under
   `Libraries/`. The B4J IDE then shows the `PDFBox` type
   (`@ShortName("PDFBox")`).

## B4J usage

```vb
Dim pdf As PDFBox
pdf.Initialize("input.pdf")
Log("pages: " & pdf.GetNumberOfPages)

' Render a page (0-based page index here)
Dim img As Image = pdf.GetImageOfOnePage(150, 0)

' Lines with coordinates: "x<TAB>y<TAB>width<TAB>height<TAB>text"
Dim lines As List = pdf.GetLinesOfPages

' Reading order for page 1 (1-based). Boxes are a flat list of
' normalized x,y,width,height values in reading order.
Dim boxes As List
boxes.Initialize
boxes.Add(0.1) : boxes.Add(0.2) : boxes.Add(0.6) : boxes.Add(0.05)
Dim matched As Int = pdf.SortTextByBoxes(1, boxes)

' Fonts and garbled text
Log(pdf.GetFontReport)
If pdf.NeedsGarbledTextRepair Then
    Dim report As String = pdf.RepairGarbledTextForce("fixed.pdf", fontPaths)
    Log(report)
End If

pdf.Close
```

## API reference (wrapper)

| Method | Description |
| --- | --- |
| `Initialize(filePath)` | Load the PDF. |
| `GetNumberOfPages()` | Page count. |
| `GetImagesOfPages(dpi)` | Render all pages to JavaFX images. |
| `GetImageOfOnePage(dpi, pageIndex)` | Render one page (0-based). |
| `ExtractImagesOfOnePage(pageIndex)` | Extract embedded images of one page. |
| `GetLinesOfPages()` / `GetLinesOfOnePage(pageNum)` | Lines with `x,y,w,h,text`, values normalized to the page. |
| `GetWordsOfPages()` / `GetWordsOfOnePage(pageNum)` | Same format for text runs. |
| `SortTextByBoxes(pageNum, boxes)` | Reorder text blocks of a page (1-based) to the given normalized boxes. Accepts a flat list or a list of 4-number arrays. |
| `SortTextByBoxesInPoints(pageNum, boxes)` | Same, with page-point coordinates. |
| `GetFontReport()` | Human-readable font report with garbled flags and reference-font hints. |
| `GetEmbeddedFontNames()` | Distinct font names without the subset prefix. |
| `NeedsGarbledTextRepair()` | Cheap scan: does the document need repair? |
| `RepairGarbledText(out, fonts)` | Rebuild missing/broken ToUnicode maps. |
| `RepairGarbledTextWithOverrides(out, fonts, overrides)` | Repair plus a correction dictionary. |
| `RepairGarbledTextForce(out, fonts)` | Ignore existing ToUnicode and rebuild every font. Use when the file has a *wrong* ToUnicode table. |
| `RepairGarbledTextForceWithOverrides(out, fonts, overrides)` | Force rebuild plus dictionary. |
| `Close()` | Close the document. |

`fonts` is a semicolon-separated list of font files or directories.

## Garbled text detection and repair

### Why text copies as garbage

Fonts made by 方正书版 (FzBookMaker) often embed subset glyphs named `G21`,
`G22`, … with a custom encoding. They usually have no `ToUnicode` table, so
readers can draw the glyphs but cannot map them back to Unicode. Some exports
contain a `ToUnicode` table that is *present but wrong* (CJK glyphs mapped to
`! " #` or private-use characters).

### Detection

```java
if (GarbledTextFixer.needsRepair(document)) {
    // run repair
}
```

Detection is cheap (about 0.5–2 s for a 30-page standard) and does not load
reference fonts. It parses the raw `ToUnicode` CMap, checks for missing or
private mappings, detects CJK glyphs mapped to Latin characters, and applies a
document-level threshold so a few decorative fonts do not flag a readable file.

### Repair

Glyphs actually used in the document are rasterized through PDFBox and compared
with reference fonts. Matches are written back as a new `ToUnicode` CMap; the
page content is not modified, so rendering stays pixel-identical.

```java
GarbledTextFixer.Options options = new GarbledTextFixer.Options()
        .setMaxReferenceFonts(12);

options.addReferenceFont(new File("FangZhengShuSongJianTi-1.ttf"));
options.addReferenceFont(new File("FangZhengHeiTiJianTi-1.ttf"));
options.addReferenceFont(new File("C:/Windows/Fonts/simsun.ttc"));
options.addReferenceFont(new File("C:/Windows/Fonts/simhei.ttf"));
options.addReferenceFont(new File("C:/Windows/Fonts/times.ttf"));
options.addReferenceFont(new File("C:/Windows/Fonts/timesbd.ttf"));
options.addReferenceFont(new File("C:/Windows/Fonts/arial.ttf"));

// Only for files whose ToUnicode exists but is wrong:
// options.setForceRepair(true);

GarbledTextFixer.Result result = GarbledTextFixer.repair(document, options);
document.save("fixed.pdf");
System.out.println(result.toText());
```

### Reference fonts

The repairer does **not** bundle fonts. Provide fonts you are allowed to use:

* Chinese body text: the matching 方正 fonts (best accuracy), or
  SimSun / SimHei / KaiTi / FangSong.
* Latin, digits and symbols: Times New Roman, Arial, etc.
* `GetFontReport()` suggests a font family per embedded font, e.g. `FZSSJW.TTF`.

Build the reference index once; it is cached in `~/.jpdfbox/glyphcache`. Pass
`-Xmx1g` or more when using many CJK reference fonts.

### Correction dictionary

Low-confidence glyphs are listed in the report:

```text
YHZIZA+FzBookMaker0DlFont0#f6e1a2f2#0x2b  s 0.93 / S 0.94
```

Write the corrections to a UTF-8 file:

```text
YHZIZA+FzBookMaker0DlFont0#f6e1a2f2#0x2b=s
```

and load it with `options.loadOverrides(file)` or
`RepairGarbledTextWithOverrides`. The dictionary is document-specific.

### Accuracy

On the GB/T 150.1~150.4-2024 sample (30 pages, 311 font objects):

| Mode | Mapped codes | Low confidence | Character accuracy |
| --- | --- | --- | --- |
| Automatic | 5880 / 5947 | 573 | readable, some punctuation/symbols wrong |
| Automatic + dictionary | 5942 / 5947 | 0 | 100 % on the single-page regression |

Even with the original fonts, automatic matching is not mathematically 100 %:
different characters can share an identical outline (e.g. `.` and `．` in FZHei),
and decorative shapes have no unique Unicode.

## ImageTrans integration

ImageTrans (`ImageTrans.jar`, JavaFX) uses this library for its PDF import and
PDF export steps. There are two integration levels: the Maven artifact for Java
code, and the B4J wrapper when ImageTrans calls into a B4J module.

### 1. Dependency

ImageTrans's build depends on:

```xml
<dependency>
  <groupId>org.xulihang.imagetrans</groupId>
  <artifactId>pdfbox</artifactId>
  <version>0.0.1</version>
</dependency>
```

The runtime classpath also needs `pdfbox-2.0.31.jar`, `fontbox-2.0.31.jar` and
`commons-logging`. The B4J side uses the packaged library and `jCore.jar`.

### 2. Importing a PDF

1. Render pages to images with `PDF2Image.RenderToImages` or
   `PDFBox.GetImageOfOnePage`.
2. Read the existing text layer with `PDFTextStripperWithLocations` (lines or
   words). The output is tab-separated `x y width height text`, normalized to
   the page size. ImageTrans uses these boxes as OCR results so a text PDF can
   be translated without running OCR on every page.
3. When the PDF has no usable text layer (scanned pages), ImageTrans runs OCR on
   the rendered images instead.

```java
PDDocument document = PDDocument.load(new File(input));
List<BufferedImage> pages = PDF2Image.RenderToImages(document, 200);
List<String> lines = PDFTextStripperWithLocations.extractLines(document);
```

### 3. Reading order

PDF text order often does not follow the visual reading order, especially for
multi-column or DDV-produced files. ImageTrans computes the correct order (from
detection, panels, or the DDV layout), then asks this library to rewrite the
content stream so later copy/paste and export follow that order.

The wrapper accepts the flat list of doubles exactly as ImageTrans sends it:

```java
PDFBoxWrapper wrapper = new PDFBoxWrapper();
wrapper.Initialize(input);

List<Double> boxes = new ArrayList<Double>();
for (double v : normalizedBoxes) {   // x, y, width, height ... in reading order
    boxes.add(v);
}
int matched = wrapper.SortTextByBoxes(pageNum, boxes);
wrapper.document.save(output);
wrapper.Close();
```

`SortTextByBoxesInPoints` is the same for page-point coordinates. The sorter
moves whole `BT … ET` blocks, including blocks nested in Form XObjects, so the
visual result does not change.

### 4. Searchable PDF export

`Export PDF` in ImageTrans writes the OCR/translation text back with
`SearchablePDFCreator`:

```java
PDFont font = SearchablePDFCreator.loadFont(document, fontPath);
OCRResult result = new OCRResult(lines);   // TextLine: left, top, width, height, angle, text
PDPageContentStream cs = new PDPageContentStream(document, page,
        PDPageContentStream.AppendMode.APPEND, true, true);
SearchablePDFCreator.addTextOverlay(cs, result, imageHeight, page, font, scale, false);
cs.close();
```

`addTextOverlay` supports an invisible text layer (`displayText = false`) on top
of the original image, or a visible translated layer.

### 5. Garbled PDFs (FzBookMaker)

Some source PDFs copy as garbage. ImageTrans should check first and repair the
document in memory (or write a repaired copy) before extraction:

```java
if (GarbledTextFixer.needsRepair(document)) {
    GarbledTextFixer.Options options = new GarbledTextFixer.Options();
    for (File f : GarbledTextFixer.parseFontPaths(fontPaths)) {
        options.addReferenceFont(f);
    }
    // Wrong-but-present ToUnicode tables, common in FzBookMaker exports:
    options.setForceRepair(true);
    // Optional document-specific corrections:
    // options.loadOverrides(new File(overridesPath));
    GarbledTextFixer.repair(document, options);
}
```

B4J equivalent:

```vb
If pdf.NeedsGarbledTextRepair Then
    Dim report As String = pdf.RepairGarbledTextForceWithOverrides( _
        repairedPath, fontPaths, overridesPath)
End If
```

Recommended ImageTrans behavior:

| Situation | Action |
| --- | --- |
| `NeedsGarbledTextRepair = false` | Normal import. |
| `true` and the repair report shows high confidence | Import the repaired PDF. |
| `true` with many low-confidence glyphs | Ask for the matching 方正 font, or provide an overrides file, then repair again. |
| Scanned PDF (no text layer) | Skip repair; use OCR. |

The repair is best-effort. It never changes rendering, so a partially repaired
PDF still displays and exports correctly; only the copied text is affected.

### 6. Suggested pipeline for the ImageTrans document template

```
Import PDF
  → NeedsGarbledTextRepair?
        yes → RepairGarbledTextForce (reference fonts from ImageTrans font dir)
  → Render pages to images
  → Extract existing text boxes (or OCR)
  → Sort by reading order (SortTextByBoxes)
  → Translate
  → Generate translated images
  → Export PDF (SearchablePDFCreator)
```

## Tests

Manual test entry points (they use hard-coded sample paths):

| Class | Purpose |
| --- | --- |
| `DetectGarbledText` | Print `needsRepair` and the font report for PDFs given on the command line. |
| `FixGarbledText` | Repair a PDF; supports `--force`, reference fonts/directories and `.txt` override files. |

```bash
java -cp "target/classes;libs/pdfbox-2.0.31.jar;libs/fontbox-2.0.31.jar;commons-logging-1.2.jar" \
  pdfbox.DetectGarbledText "sample.GBT.150.1.4-2024.pdf"

java -cp "..." pdfbox.FixGarbledText \
  "sample.GBT.150.1.4-2024.pdf" "sample_fixed.pdf" --force \
  "C:/Users/me/AppData/Local/Microsoft/Windows/Fonts/FangZhengShuSongJianTi-1.ttf" \
  "C:/Windows/Fonts/simsun.ttc" "C:/Windows/Fonts/times.ttf"
```

`SortTextWrapperTest` and `SortTextDdv` exercise the reading-order sorter and
contain local paths from development; adjust them before running.

## Notes

* **Threading**: detection is fast (about 1–2 s); repair builds a reference glyph
  index (15–30 s the first time, cached afterwards). Run either off the UI thread.
* **Memory**: use `-Xmx1g` or more when loading several CJK reference fonts.
* **Fonts**: reference fonts are not distributed with this project. 方正 fonts
  require a license; do not bundle them without permission.
* **Subset fonts in the PDF** cannot be used as reference fonts: they only
  contain private glyph names and no Unicode cmap.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
