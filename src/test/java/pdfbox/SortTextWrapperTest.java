package pdfbox;

import anywheresoftware.b4a.objects.collections.List;

/** Mimics the B4J call with a flat list of doubles, as ImageTrans does. */
public class SortTextWrapperTest {

    public static void main(String[] args) throws Exception {
        String input = "G:\\imagetrans_project\\readingorder\\out\\ddv sample.pdf (left).pdf";
        String output = "G:\\imagetrans_project\\readingorder\\out\\ddv_wrapper_sorted.pdf";

        PDFBoxWrapper wrapper = new PDFBoxWrapper();
        wrapper.Initialize(input);

        double[] values = {
                0.156590084643289, 0.18725951261222745, 0.44316807738814995, 0.04446344591705857,
                0.156590084643289, 0.2791791363830697, 0.5937122128174124, 0.04446344591705857,
                0.156590084643289, 0.3467293715262933, 0.6608222490931076, 0.04446344591705857,
                0.10580411124546554, 0.904232578024797, 0.38814993954050786, 0.012398460880718255,
                0.10580411124546554, 0.9333048311244121, 0.35066505441354295, 0.007268063274903805,
                0.10580411124546554, 0.9478409576742197, 0.3234582829504232, 0.007268063274903805};

        List boxes = new List();
        boxes.Initialize();
        for (double value : values) {
            boxes.Add(value);
        }
        System.out.println("boxes: " + boxes.getObject());

        int matched = wrapper.SortTextByBoxes(1, boxes);
        System.out.println("matched: " + matched);
        System.out.println("after: "
                + new org.apache.pdfbox.text.PDFTextStripper().getText(wrapper.document).trim()
                        .replace("\n", " | "));

        wrapper.document.save(output);
        wrapper.Close();
        System.out.println("saved: " + output);
    }
}
