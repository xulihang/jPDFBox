package pdfbox;

public class TextLine {
    public double left;
    public double top;
    public double width;
    public double height;
    public String text;
    /**
     * Angle of the text line relative to the horizontal axis, in degrees,
     * measured clockwise in the original (image) coordinate space.
     * 0 means horizontal text (left to right).
     */
    public double angle;

    public TextLine(double left, double top, double width, double height, String text) {
        this(left, top, width, height, 0.0, text);
    }

    public TextLine(double left, double top, double width, double height, double angle, String text) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
        this.angle = angle;
        this.text = text;
    }
}