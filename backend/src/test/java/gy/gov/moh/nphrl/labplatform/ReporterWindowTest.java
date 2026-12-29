package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The checks of a closed {@link ReporterWindow} that can be shown without a process (privacy review of unit M2-U2b):
 * {@link ReporterWindow.Closed#holdsNoValue} catches a cut copy and a split copy of the plain note, which the
 * whole-marker check alone lets through; and {@link ReporterWindow.Event#messagesWithheld} is true only for an event
 * that carries a throwable whose every message is the redacting appender's fixed text. Built from texts and events made
 * here; every value is synthetic.
 */
@MarkerBoundary
class ReporterWindowTest {

    private static final Marker NOTE = SyntheticMarkers.REPORTER_NOTE;

    /**
     * The middle of the 18-character note, as a number of its own and not from {@link ReporterWindow#PLAIN_FRAGMENT}: the
     * even split is the one that only a fragment of 9 or fewer catches, so a longer fragment turns the split cases red.
     */
    private static final int HALF_OF_THE_NOTE = 9;

    private static final String APPLICATION_LOGGER = "gy.gov.moh.nphrl.labplatform.invented.Probe";

    // ==== The plain note's fragments ====

    @Test
    void aWindowWithoutAnyCopyPasses() {
        assertThatCode(() -> closed("an ordinary line\nanother ordinary line", "an ordinary event")
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .doesNotThrowAnyException();
    }

    @Test
    void aCutCopyInTheTextFails() {
        String cut = head(NOTE, ReporterWindow.PLAIN_FRAGMENT + 1);

        assertThatThrownBy(() -> closed("before " + cut + " after", "an ordinary event")
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("run(s) of " + ReporterWindow.PLAIN_FRAGMENT + " characters of " + NOTE.name());
    }

    @Test
    void aCopySplitOverTwoLinesOfTheTextFails() {
        int half = HALF_OF_THE_NOTE;
        String split = head(NOTE, half) + "\n" + tail(NOTE, half);

        assertThatThrownBy(() -> closed("before " + split + " after", "an ordinary event")
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("characters of " + NOTE.name());
    }

    @Test
    void aCopySplitOverTwoEventsFails() {
        int half = HALF_OF_THE_NOTE;

        assertThatThrownBy(() -> new ReporterWindow.Closed(
                                "fragments",
                                "an ordinary line",
                                List.of(event(head(NOTE, half), List.of()), event(tail(NOTE, half), List.of())))
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("characters of " + NOTE.name());
    }

    /** The limit, stated: a copy cut to fewer characters than a fragment is not caught. */
    @Test
    void aCopyCutShorterThanAFragmentIsNotCaught() {
        String shortCut = head(NOTE, ReporterWindow.PLAIN_FRAGMENT - 1);

        assertThatCode(() -> closed("before " + shortCut + " after", "an ordinary event")
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .doesNotThrowAnyException();
    }

    // ==== The withheld message on the reporter's own event ====

    @Test
    void anEventWhoseEveryThrowableMessageIsWithheldIsSo() {
        assertThat(event("line", List.of("[message withheld]", "[message withheld; SQLSTATE 08006]"))
                        .messagesWithheld())
                .isTrue();
    }

    @Test
    void anEventWithoutAThrowableOrWithAMessageNotWithheldIsNot() {
        assertThat(event("line", List.of()).messagesWithheld())
                .as("no throwable")
                .isFalse();
        assertThat(event("line", List.of("[message withheld]", "a cause's own text"))
                        .messagesWithheld())
                .as("one message of the chain not withheld")
                .isFalse();
    }

    /**
     * Exactly the fixed texts (code review of M2-U2b, second reader): a text that begins like the withheld message but
     * goes on, or a state of the wrong form, is not withheld; the text of a proxy at a bound is.
     */
    @Test
    void onlyTheExactFixedTextsCountAsWithheld() {
        assertThat(event("line", List.of("[message withheld] and then the original"))
                        .messagesWithheld())
                .as("the fixed text followed by more")
                .isFalse();
        assertThat(event("line", List.of("[message withheld; SQLSTATE 0800]")).messagesWithheld())
                .as("a state of four characters")
                .isFalse();
        assertThat(event("line", List.of("[message withheld; causes beyond this point not copied]"))
                        .messagesWithheld())
                .as("a proxy at a bound")
                .isTrue();
    }

    /** What {@code holdsNoValue} reads includes the throwables' messages as the proxies give them. */
    @Test
    void aValueInAThrowablesMessageFails() {
        assertThatThrownBy(() -> new ReporterWindow.Closed(
                                "fragments",
                                "an ordinary line",
                                List.of(event("an ordinary event", List.of(whole(NOTE)))))
                        .holdsNoValue(SyntheticMarkers.REPORTER_VALUES))
                .isInstanceOf(AssertionError.class);
    }

    // ==== The console lines below INFO ====

    /**
     * A library's line at DEBUG in the console's fixed form fails the text check (code review of M2-U2b, second
     * reader), and the same line at INFO, or an application's line at DEBUG, does not.
     */
    @Test
    void aLibraryLineAtDebugInTheTextFails() {
        String library = "2026-12-15T10:00:00.000-04:00 DEBUG 4242 --- [lab-platform] [           main] "
                + "o.h.r.j.i.ResourceRegistryStandardImpl   : an ordinary library line";
        assertThatThrownBy(() -> closed(library, "an ordinary event").holdsNoLibraryLineBelowInfo())
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("console lines below INFO from a library");
        assertThatCode(() -> closed(library.replace(" DEBUG ", "  INFO "), "an ordinary event")
                        .holdsNoLibraryLineBelowInfo())
                .doesNotThrowAnyException();
        assertThatCode(() -> closed(
                                library.replace("o.h.r.j.i.ResourceRegistryStandardImpl", "g.g.m.n.l.invented.Probe"),
                                "an ordinary event")
                        .holdsNoLibraryLineBelowInfo())
                .doesNotThrowAnyException();
    }

    /** A failure message never prints a throwable's message, only whether it was withheld. */
    @Test
    void anEventsTextNamesNoThrowableMessage() {
        assertThat(event("line", List.of("a cause's own text")).toString())
                .doesNotContain("a cause's own text")
                .contains("messages withheld: false");
    }

    // ==== Helpers ====

    private static ReporterWindow.Closed closed(String text, String eventMessage) {
        return new ReporterWindow.Closed("fragments", text, List.of(event(eventMessage, List.of())));
    }

    private static ReporterWindow.Event event(String message, List<String> throwableMessages) {
        List<String> classNames = throwableMessages.stream()
                .map(each -> IllegalStateException.class.getName())
                .toList();
        return new ReporterWindow.Event(APPLICATION_LOGGER, Level.ERROR, message, classNames, throwableMessages);
    }

    /** A marker's whole text (as a throwable's message here). */
    static String whole(Marker marker) {
        return marker.boundaryText();
    }

    /** The first {@code k} characters of a marker's text (a test builds a copy cut or split there). */
    static String head(Marker marker, int k) {
        return marker.boundaryText().substring(0, k);
    }

    /** The marker's characters from {@code k} on. */
    static String tail(Marker marker, int k) {
        return marker.boundaryText().substring(k);
    }
}
