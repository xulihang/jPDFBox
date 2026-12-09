package pdfbox;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

public class SortTextDdv {

    public static void main(String[] args) throws IOException {
        String input = args.length > 0 ? args[0]
                : "G:\\imagetrans_project\\readingorder\\out\\ddv sample.pdf (left).pdf";
        String output = args.length > 1 ? args[1]
                : "G:\\imagetrans_project\\readingorder\\out\\ddv sample.pdf (left)_sorted.pdf";
        int pageNum = args.length > 2 ? Integer.parseInt(args[2]) : 1;
        String boxesFile = args.length > 3 ? args[3] : null;

        List<String> boxes = boxesFile != null
                ? Files.readAllLines(new File(boxesFile).toPath(), Charset.forName("UTF-8"))
                : page1Boxes();
        boxes = trim(boxes);

        PDDocument document = PDDocument.load(new File(input));

        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageNum);
        stripper.setEndPage(pageNum);
        System.out.println("before page " + pageNum + ":");
        printLines(stripper.getText(document), Integer.MAX_VALUE);

        int matched = PDFTextSorter.sortPage(document, pageNum, boxes, true);
        System.out.println("matched: " + matched);

        System.out.println("after page " + pageNum + ":");
        printLines(stripper.getText(document), Integer.MAX_VALUE);

        document.save(output);
        document.close();
        System.out.println("saved: " + output);
    }

    private static List<String> page1Boxes() {
        return Arrays.asList(
                "0.156590084643289,0.18725951261222745,0.44316807738814995,0.04446344591705857",
                "0.156590084643289,0.2791791363830697,0.5937122128174124,0.04446344591705857",
                "0.156590084643289,0.3467293715262933,0.6608222490931076,0.04446344591705857",
                "0.10580411124546554,0.904232578024797,0.38814993954050786,0.012398460880718255",
                "0.10580411124546554,0.9333048311244121,0.35066505441354295,0.007268063274903805",
                "0.10580411124546554,0.9478409576742197,0.3234582829504232,0.007268063274903805");
    }

    private static List<String> trim(List<String> lines) {
        List<String> result = new ArrayList<String>();
        for (String line : lines) {
            if (line.trim().length() > 0 && !line.trim().startsWith("#")) {
                result.add(line.trim());
            }
        }
        return result;
    }

    private static void printLines(String text, int max) {
        String[] lines = text.split("\\r?\\n");
        int n = 0;
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                continue;
            }
            System.out.println("  [" + n + "] " + line);
            if (++n >= max) {
                break;
            }
        }
    }
}
