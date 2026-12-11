package pdfbox;

import java.io.File;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Manual test for {@link GarbledTextFixer}.
 *
 * <pre>
 * java -cp ... pdfbox.FixGarbledText input.pdf output.pdf font1.ttf font2.ttf ...
 * </pre>
 */
public class FixGarbledText {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: FixGarbledText in.pdf out.pdf [reference fonts/dirs...]");
            return;
        }
        File input = new File(args[0]);
        File output = new File(args[1]);

        GarbledTextFixer.Options options = new GarbledTextFixer.Options()
                .setVerbose(true)
                .setMaxReferenceFonts(12);
        boolean force = false;
        for (int i = 2; i < args.length; i++) {
            if ("--force".equals(args[i])) {
                force = true;
                continue;
            }
            File f = new File(args[i]);
            if (f.getName().toLowerCase().endsWith(".txt")) {
                options.loadOverrides(f);
            } else if (f.isDirectory()) {
                options.addReferenceFontDirectory(f);
            } else {
                options.addReferenceFont(f);
            }
        }

        options.setForceRepair(force);
        long t0 = System.currentTimeMillis();
        GarbledTextFixer.Result result = GarbledTextFixer.repairFile(input, output, options);
        System.out.println(result.toText());
        System.out.println("total time: " + (System.currentTimeMillis() - t0) + " ms");

        PDDocument doc = PDDocument.load(output);
        try {
            for (int page : new int[]{1, 11, 21, 30}) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(doc);
                System.out.println("===== page " + page + " =====");
                System.out.println(text.length() > 700 ? text.substring(0, 700) : text);
            }
        } finally {
            doc.close();
        }
    }
}
