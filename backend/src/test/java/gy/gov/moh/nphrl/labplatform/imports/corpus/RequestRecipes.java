package gy.gov.moh.nphrl.labplatform.imports.corpus;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The request recipes of Erratum 1, item E18 (plan section 5c, step S5.2): raw HTTP/1.1 requests, not files, for the
 * raw-socket tests of S5.10b and S5.10f. Each is a request head (request line, headers, the empty line) and a body. A
 * test sends the head and as much of the body as its case needs (all, half, or none) and adds what the running server
 * needs ({@link RawRequest#withHeader}, for a bearer token or a session cookie).
 *
 * <p>Every request is {@code POST /api/v1/imports?department=haem-chem&test=glucose} with {@code Host: localhost}.
 */
public final class RequestRecipes {

    /** The request target of every recipe. */
    public static final String TARGET = "/api/v1/imports?department=haem-chem&test=glucose";

    /** The multipart boundary of the multipart recipe. */
    public static final String BOUNDARY = "corpus-boundary-5252";

    /** The size of the one chunk of the chunked recipe (1 KiB, E22's case). */
    public static final int CHUNK = 1024;

    private RequestRecipes() {}

    /** A raw request: its head (ending with the empty line) and its body. Accessors return copies. */
    public record RawRequest(String name, byte[] head, byte[] body) {

        public RawRequest {
            head = head.clone();
            body = body.clone();
        }

        @Override
        public byte[] head() {
            return head.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        /** The same request with one more header line, put before the empty line. */
        public RawRequest withHeader(String headerName, String value) {
            String text = new String(head, StandardCharsets.US_ASCII);
            String end = "\r\n\r\n";
            String extended =
                    text.substring(0, text.length() - end.length()) + "\r\n" + headerName + ": " + value + end;
            return new RawRequest(name, extended.getBytes(StandardCharsets.US_ASCII), body);
        }

        /** The head and the whole body, as one array. */
        public byte[] whole() {
            byte[] whole = Arrays.copyOf(head, head.length + body.length);
            System.arraycopy(body, 0, whole, head.length, body.length);
            return whole;
        }

        /** The name and sizes only. */
        @Override
        public String toString() {
            return "RawRequest[" + name + ", head " + head.length + " bytes, body " + body.length + " bytes]";
        }
    }

    /** Every recipe, in a fixed order. */
    public static List<RawRequest> all() {
        return List.of(
                textCsvTemplate(),
                chunkedWithoutLength(),
                multipartTemplate(),
                formEncodedTemplate(),
                sixMiBExpectingContinue(),
                sixMiBWithoutExpect());
    }

    /** The glucose template as {@code text/csv} with its length: the ordinary upload, the base of S5.10b's cases. */
    public static RawRequest textCsvTemplate() {
        byte[] body = SyntheticFiles.template("glucose").bytes();
        return request("text-csv-template", body, "Content-Type: text/csv", "Content-Length: " + body.length);
    }

    /**
     * No {@code Content-Length}: {@code Transfer-Encoding: chunked} and one chunk of 1 KiB (the first 1,024 bytes of the
     * 20,001-row file), with no last chunk after it: the sender then waits.
     */
    public static RawRequest chunkedWithoutLength() {
        byte[] data = Arrays.copyOf(
                HostileFiles.ascii(CsvText.write(SyntheticFiles.withHeader(
                        "glucose", HostileFiles.manyRows(HostileFiles.ROWS_OVER_THE_HARD_BOUND, HostileFiles.SEED)))),
                CHUNK);
        byte[] body = HostileFiles.concat(ascii(Integer.toHexString(CHUNK) + "\r\n"), data, ascii("\r\n"));
        return request("chunked-without-length", body, "Content-Type: text/csv", "Transfer-Encoding: chunked");
    }

    /** The glucose template sent as {@code multipart/form-data}: one part, named {@code file}. */
    public static RawRequest multipartTemplate() {
        byte[] template = SyntheticFiles.template("glucose").bytes();
        byte[] body = HostileFiles.concat(
                ascii("--" + BOUNDARY + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\"glucose.csv\"\r\n"
                        + "Content-Type: text/csv\r\n"
                        + "\r\n"),
                template,
                ascii("\r\n--" + BOUNDARY + "--\r\n"));
        return request(
                "multipart-template",
                body,
                "Content-Type: multipart/form-data; boundary=" + BOUNDARY,
                "Content-Length: " + body.length);
    }

    /** The glucose template as a form field {@code file}, URL-encoded. */
    public static RawRequest formEncodedTemplate() {
        String text = SyntheticFiles.templateText("glucose");
        byte[] body = ascii("file=" + URLEncoder.encode(text, StandardCharsets.UTF_8));
        return request(
                "form-encoded-template",
                body,
                "Content-Type: application/x-www-form-urlencoded",
                "Content-Length: " + body.length);
    }

    /** The 6 MiB body declared with {@code Expect: 100-continue}: the sender sends the head and waits. */
    public static RawRequest sixMiBExpectingContinue() {
        byte[] body = HostileFiles.sixMiBBody();
        return request(
                "six-mib-expecting-continue",
                body,
                "Content-Type: text/csv",
                "Content-Length: " + body.length,
                "Expect: 100-continue");
    }

    /** The same 6 MiB body without {@code Expect}. */
    public static RawRequest sixMiBWithoutExpect() {
        byte[] body = HostileFiles.sixMiBBody();
        return request("six-mib-without-expect", body, "Content-Type: text/csv", "Content-Length: " + body.length);
    }

    private static RawRequest request(String name, byte[] body, String... headers) {
        List<String> lines = new ArrayList<>();
        lines.add("POST " + TARGET + " HTTP/1.1");
        lines.add("Host: localhost");
        lines.addAll(List.of(headers));
        String head = String.join("\r\n", lines) + "\r\n\r\n";
        return new RawRequest(name, ascii(head), body);
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
