package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Reads a PDF summary back for the tests (plan S3.10): its text per page (digits in their cells read without spurious
 * spaces), its Info strings, and every name and string of its object structure (to prove there is no active content and
 * no identifier, without matching bytes inside compressed streams or font programs).
 */
final class PdfChecks {

    /**
     * Names that would make a PDF act or carry something beyond its text and drawing (U1-10), and {@code Metadata} (an
     * XMP stream, whose contents the walk below does not read; privacy review S3.10 U1c, S3).
     */
    static final List<String> ACTIVE = List.of(
            "JavaScript",
            "JS",
            "OpenAction",
            "AA",
            "URI",
            "Launch",
            "EmbeddedFile",
            "EmbeddedFiles",
            "AcroForm",
            "Annots",
            "RichMedia",
            "XFA",
            "SubmitForm",
            "GoToR",
            "ImportData",
            "MarkInfo",
            "Metadata");

    private PdfChecks() {}

    /** A loaded summary: its pages' text, its Info strings, and every name and string in its objects. */
    record Read(int pages, List<String> pageTexts, List<String> info, Set<String> names, List<String> strings) {

        String text() {
            return String.join("\n", pageTexts);
        }

        /** Every text a scan must cover: the pages, the Info dictionary and the strings of the object structure. */
        List<String> everything() {
            List<String> all = new ArrayList<>(pageTexts);
            all.addAll(info);
            all.addAll(strings);
            return all;
        }
    }

    /**
     * D51 over a summary, as counts (plan S3b.13, "The PDF scans are pinned as counts"): the pages before the
     * antibiogram, the Info strings, the object strings and {@code extra} (the file name) match no list; on the
     * antibiogram pages (from page 3) each reference name occurs exactly once when the key draws it ({@code keyNames})
     * and never otherwise, and the antibiogram pages' text with those occurrences taken out, one by one, matches no list.
     * Returns every problem (none expected).
     *
     * @param keyNames the names the key draws, worked out from the antibiogram answer the file was drawn from
     * @param referenceNames every reference name, read from the API or {@code antibiotics.json}, never from the file
     */
    static List<String> d51Problems(
            Read read,
            List<String> extra,
            java.util.Collection<String> keyNames,
            java.util.Collection<String> referenceNames,
            List<java.util.regex.Pattern> lists) {
        List<String> problems = new ArrayList<>();
        int firstAntibiogram = SummaryPdf.FIRST_ANTIBIOGRAM_PAGE - 1;
        List<String> outside = new ArrayList<>(read.pageTexts().subList(0, Math.min(firstAntibiogram, read.pages())));
        outside.addAll(read.info());
        outside.addAll(read.strings());
        outside.addAll(extra);
        String antibiogram = read.pages() > firstAntibiogram
                ? String.join("\n", read.pageTexts().subList(firstAntibiogram, read.pages()))
                : "";
        for (String name : referenceNames) {
            int expected = keyNames.contains(name) ? 1 : 0;
            int found = 0;
            for (int at = antibiogram.indexOf(name); at >= 0; at = antibiogram.indexOf(name, at + name.length())) {
                found++;
            }
            if (found != expected) {
                problems.add(
                        "the reference name [" + name + "] occurs " + found + " times, the key draws it " + expected);
            }
            for (int index = 0; index < expected; index++) {
                antibiogram = antibiogram.replaceFirst(java.util.regex.Pattern.quote(name), "");
            }
        }
        outside.add(antibiogram);
        for (String text : outside) {
            for (java.util.regex.Pattern list : lists) {
                if (list.matcher(text).find()) {
                    problems.add(list + " in [" + text + "]");
                }
            }
        }
        return problems;
    }

    static Read read(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            List<String> pages = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                PDFTextStripper stripper = stripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                pages.add(stripper.getText(document));
            }
            PDDocumentInformation information = document.getDocumentInformation();
            List<String> info = new ArrayList<>();
            for (String key : information.getMetadataKeys()) {
                String value = information.getCustomMetadataValue(key);
                if (value != null) {
                    info.add(value);
                }
            }
            Set<String> names = new LinkedHashSet<>();
            List<String> strings = new ArrayList<>();
            Set<COSBase> seen = new HashSet<>();
            walk(document.getDocument().getTrailer(), names, strings, seen);
            for (Map.Entry<COSObjectKey, Long> entry :
                    document.getDocument().getXrefTable().entrySet()) {
                COSObject object = document.getDocument().getObjectFromPool(entry.getKey());
                walk(object.getObject(), names, strings, seen);
            }
            return new Read(document.getNumberOfPages(), pages, info, names, strings);
        }
    }

    /**
     * Names that would mean something other than vector paths and glyphs in opaque colours (U2-7): images and form
     * XObjects, transparency groups and soft masks, graphics states (where opacity lives), shadings and patterns.
     */
    static final List<String> NOT_VECTOR =
            List.of("XObject", "Image", "Form", "Group", "SMask", "ExtGState", "Shading", "Pattern");

    /** Content-stream operators that would paint anything but opaque RGB paths and text (U2-7). */
    static final Set<String> NOT_VECTOR_OPERATORS =
            Set.of("Do", "BI", "ID", "EI", "sh", "gs", "cs", "CS", "sc", "SC", "scn", "SCN", "g", "G", "k", "K");

    /**
     * Every colour a summary paints ({@code rg} and {@code RG} operands as {@code #RRGGBB}), and every problem with its
     * drawing: a name of {@link #NOT_VECTOR} anywhere in its objects, a page with a transparency group or with images,
     * graphics states, shadings or patterns in its resources, or an operator of {@link #NOT_VECTOR_OPERATORS}.
     */
    record Paint(Set<String> colours, List<String> problems) {}

    static Paint paint(byte[] pdf) throws IOException {
        Set<String> colours = new java.util.TreeSet<>();
        List<String> problems = new ArrayList<>();
        Read read = read(pdf);
        for (String name : NOT_VECTOR) {
            if (read.names().contains(name)) {
                problems.add("the name /" + name);
            }
        }
        try (PDDocument document = Loader.loadPDF(pdf)) {
            int number = 0;
            for (org.apache.pdfbox.pdmodel.PDPage page : document.getPages()) {
                number++;
                if (page.getCOSObject().containsKey(COSName.GROUP)) {
                    problems.add("page " + number + ": a transparency group");
                }
                org.apache.pdfbox.pdmodel.PDResources resources = page.getResources();
                if (resources.getXObjectNames().iterator().hasNext()
                        || resources.getExtGStateNames().iterator().hasNext()
                        || resources.getShadingNames().iterator().hasNext()
                        || resources.getPatternNames().iterator().hasNext()) {
                    problems.add("page " + number + ": XObjects, graphics states, shadings or patterns");
                }
                List<Object> tokens = new org.apache.pdfbox.pdfparser.PDFStreamParser(page).parse();
                for (int index = 0; index < tokens.size(); index++) {
                    if (!(tokens.get(index) instanceof org.apache.pdfbox.contentstream.operator.Operator operator)) {
                        continue;
                    }
                    String name = operator.getName();
                    if (NOT_VECTOR_OPERATORS.contains(name)) {
                        problems.add("page " + number + ": the operator " + name);
                    }
                    if (name.equals("rg") || name.equals("RG")) {
                        StringBuilder hex = new StringBuilder("#");
                        for (int channel = 3; channel >= 1; channel--) {
                            float value = ((org.apache.pdfbox.cos.COSNumber) tokens.get(index - channel)).floatValue();
                            hex.append("%02X".formatted(Math.round(value * 255)));
                        }
                        colours.add(hex.toString());
                    }
                }
            }
        }
        return new Paint(colours, problems);
    }

    /** The colours {@link PdfTokens} allows the PDF to paint, as {@code #RRGGBB}. */
    static Set<String> tokenColours() {
        Set<String> allowed = new java.util.TreeSet<>();
        PdfTokens.ALL.forEach(colour -> allowed.add(colour.hex()));
        return allowed;
    }

    static PDFTextStripper stripper() throws IOException {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSpacingTolerance(2f);
        stripper.setLineSeparator("\n");
        return stripper;
    }

    private static void walk(COSBase base, Set<String> names, List<String> strings, Set<COSBase> seen) {
        if (base == null || !seen.add(base)) {
            return;
        }
        switch (base) {
            case COSObject object -> walk(object.getObject(), names, strings, seen);
            case COSDictionary dictionary -> {
                for (Map.Entry<COSName, COSBase> entry : dictionary.entrySet()) {
                    names.add(entry.getKey().getName());
                    walk(entry.getValue(), names, strings, seen);
                }
            }
            case COSArray array -> array.forEach(item -> walk(item, names, strings, seen));
            case COSName name -> names.add(name.getName());
            case COSString string -> strings.add(string.getString());
            default -> {}
        }
    }
}
