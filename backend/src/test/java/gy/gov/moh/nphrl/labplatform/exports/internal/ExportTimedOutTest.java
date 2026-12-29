package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UncheckedIOException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * Which failures of a PDF summary count as its time limit (plan S3.10, privacy review S3.10 U1c, S2): {@code
 * ExportService.timedOut} answers 503 "Exports are busy" for a statement refused after the transaction's deadline or
 * cancelled by its query timeout, also when wrapped in another exception, and 500 for anything else.
 */
class ExportTimedOutTest {

    @Test
    void theTimeoutsThemselvesCount() {
        assertThat(ExportService.timedOut(new QueryTimeoutException("x"))).isTrue();
        assertThat(ExportService.timedOut(new TransactionTimedOutException("x")))
                .isTrue();
    }

    @Test
    void aWrappedTimeoutCounts() {
        assertThat(ExportService.timedOut(new IllegalStateException(new QueryTimeoutException("x"))))
                .isTrue();
        assertThat(ExportService.timedOut(new IllegalStateException(new TransactionTimedOutException("x"))))
                .isTrue();
        // Several levels down.
        assertThat(ExportService.timedOut(new RuntimeException(new IllegalStateException(new UncheckedIOException(
                        "x", new java.io.IOException(new TransactionTimedOutException("x")))))))
                .isTrue();
    }

    @Test
    void anythingElseDoesNot() {
        assertThat(ExportService.timedOut(new IllegalStateException("x"))).isFalse();
        assertThat(ExportService.timedOut(new IllegalStateException(new RuntimeException("x"))))
                .isFalse();
        assertThat(ExportService.timedOut(new DataAccessResourceFailureException("x")))
                .isFalse();
    }
}
