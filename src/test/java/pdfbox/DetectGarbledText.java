package pdfbox;

import java.io.File;

import org.apache.pdfbox.pdmodel.PDDocument;

/** Detects whether a PDF needs the garbled text repair pass. */
public class DetectGarbledText {

    public static void main(String[] args) throws Exception {
        for (String path : args) {
            PDDocument document = PDDocument.load(new File(path));
            try {
                boolean needed = GarbledTextFixer.needsRepair(document);
                System.out.println("==== " + path);
                System.out.println("needsRepair = " + needed);
                System.out.println(FontLister.report(document));
            } finally {
                document.close();
            }
        }
    }
}
