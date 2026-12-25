package gy.gov.moh.nphrl.labplatform.imports.corpus;

/**
 * One file of the import corpus (plan section 5c, step S5.2): its name in the corpus, how it is made, the department
 * and test it is meant to be uploaded for, and its exact bytes.
 *
 * <p>No file of the corpus is kept as a resource. The repository normalises line endings ({@code .gitattributes}:
 * {@code * text=auto eol=lf}), so a committed file with CRLF endings or code-page bytes would not keep its bytes, and
 * {@code NoOffsetPagingRequestsTest} reads every file under {@code src/test} as UTF-8, which a hostile file is not. So
 * every file is built here, byte for byte, either from rows written out in the source ({@link Source#WRITTEN_OUT}) or
 * by a generator with a fixed seed ({@link Source#GENERATED}).
 *
 * @param name the file's name in the corpus, unique, for example {@code template/glucose.csv}
 * @param source how its bytes are made
 * @param department the department code it is meant for
 * @param test the test code whose profile it is meant to be uploaded against (for a wrong-profile file, the test it is
 *     wrongly uploaded for; for the boolean file, a test-only profile)
 * @param bytes the file's bytes; the accessor returns a copy
 */
public record CorpusFile(String name, Source source, String department, String test, byte[] bytes) {

    /** How a file's bytes are made. */
    public enum Source {
        /** Every row is written out in the corpus's source, readable in review. */
        WRITTEN_OUT,
        /** Built by a small deterministic generator (a fixed seed where anything varies); too large to write out. */
        GENERATED
    }

    public CorpusFile {
        bytes = bytes.clone();
    }

    /** A copy of the file's bytes. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    /** The file's size in bytes. */
    public int size() {
        return bytes.length;
    }

    /** The name and size only: a file's content never goes into a message. */
    @Override
    public String toString() {
        return "CorpusFile[" + name + ", " + bytes.length + " bytes]";
    }
}
