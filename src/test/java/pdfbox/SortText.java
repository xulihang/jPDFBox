package pdfbox;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

public class SortText {

    public static void main(String[] args) throws IOException {
        boolean points = args.length > 0 && "points".equalsIgnoreCase(args[0]);

        File input = new File("Your paragraph text.pdf");
        PDDocument document = PDDocument.load(input);

        PDFTextStripper stripper = new PDFTextStripper();
        System.out.println("before: " + stripper.getText(document).trim().replace("\n", " | "));

        // Text boxes in reading order: top, middle, bottom.
        // Normalized mode: left,top,width,height as fractions of the page size.
        // Points mode: the same values in page points.
        List<String> boxes = points
                ? Arrays.asList("32,10,170,20", "29,30,145,20", "29,91,145,20")
                : Arrays.asList("0.09,0.02,0.47,0.04", "0.08,0.06,0.40,0.04", "0.08,0.18,0.40,0.05");

        int matched = PDFTextSorter.sortPage(document, 1, boxes, !points);
        System.out.println("matched blocks: " + matched);

        System.out.println("after: " + stripper.getText(document).trim().replace("\n", " | "));

        document.save(points ? "proto/out/paragraph_sorted_points.pdf" : "proto/out/paragraph_sorted.pdf");
        document.close();
    }
}
