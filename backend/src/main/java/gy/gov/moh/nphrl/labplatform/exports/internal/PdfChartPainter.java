package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Area;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Mark;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Primitive;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Rect;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Stroke;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.XY;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Box;
import java.io.IOException;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDPageContentStream;

/**
 * Paints a chart's shapes ({@link ChartLayout.Geometry#primitives()}) into a page's content stream (plan S3.10, U2-7):
 * vector paths only (lines, polygons, rectangles and markers built from lines and Bézier curves), filled or stroked in
 * opaque colours of {@link PdfTokens}. No image, no transparency group, no shading or pattern. The chart's strings are
 * drawn by {@link SummaryPdfWriter} with every other string.
 */
final class PdfChartPainter {

    /** The Bézier control distance that draws a quarter circle: 4/3 (sqrt(2) - 1). */
    private static final float KAPPA = 0.5522848f;

    private static final float HOLLOW_WIDTH = 1f;

    /** Round joins, so lines meet cleanly at their points (caps stay butt, so grid lines end at the plot). */
    private static final int ROUND = 1;

    private PdfChartPainter() {}

    /** Paints the shapes in order. */
    static void paint(PDPageContentStream content, List<Primitive> primitives) throws IOException {
        content.setLineJoinStyle(ROUND);
        for (Primitive primitive : primitives) {
            switch (primitive) {
                case Area area -> {
                    fill(content, area.colour());
                    path(content, area.points());
                    content.closePath();
                    content.fill();
                }
                case Rect rect -> {
                    fill(content, rect.colour());
                    Box box = rect.box();
                    content.addRect(box.left(), box.bottom(), box.right() - box.left(), box.top() - box.bottom());
                    content.fill();
                }
                case Stroke stroke -> {
                    stroke(content, stroke.colour());
                    content.setLineWidth(stroke.width());
                    path(content, stroke.points());
                    content.stroke();
                }
                case Mark mark -> mark(content, mark);
            }
        }
    }

    private static void path(PDPageContentStream content, List<XY> points) throws IOException {
        content.moveTo(points.getFirst().x(), points.getFirst().y());
        for (int index = 1; index < points.size(); index++) {
            content.lineTo(points.get(index).x(), points.get(index).y());
        }
    }

    private static void mark(PDPageContentStream content, Mark mark) throws IOException {
        float r = ChartLayout.MARKER_RADIUS;
        float x = mark.centre().x();
        float y = mark.centre().y();
        if (mark.hollow()) {
            stroke(content, mark.colour());
            content.setLineWidth(HOLLOW_WIDTH);
            // Inside the outline's width, so a hollow marker is no larger than a filled one.
            r -= HOLLOW_WIDTH / 2;
        } else {
            fill(content, mark.colour());
        }
        switch (mark.shape()) {
            case CIRCLE -> {
                float k = KAPPA * r;
                content.moveTo(x + r, y);
                content.curveTo(x + r, y + k, x + k, y + r, x, y + r);
                content.curveTo(x - k, y + r, x - r, y + k, x - r, y);
                content.curveTo(x - r, y - k, x - k, y - r, x, y - r);
                content.curveTo(x + k, y - r, x + r, y - k, x + r, y);
            }
            case TRIANGLE -> {
                float side = r * 1.2f;
                content.moveTo(x, y + side);
                content.lineTo(x + side, y - side * 0.8f);
                content.lineTo(x - side, y - side * 0.8f);
            }
        }
        content.closePath();
        if (mark.hollow()) {
            content.stroke();
        } else {
            content.fill();
        }
    }

    private static void fill(PDPageContentStream content, PdfTokens.Colour colour) throws IOException {
        content.setNonStrokingColor(colour.red(), colour.green(), colour.blue());
    }

    private static void stroke(PDPageContentStream content, PdfTokens.Colour colour) throws IOException {
        content.setStrokingColor(colour.red(), colour.green(), colour.blue());
    }
}
