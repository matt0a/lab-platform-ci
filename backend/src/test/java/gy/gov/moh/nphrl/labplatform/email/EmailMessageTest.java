package gy.gov.moh.nphrl.labplatform.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The email port's message (plan M2.3): the idempotency key is required and non-blank, because every retry of the same
 * email must carry the same key to its provider; the other parts are required as before. Synthetic texts only.
 */
class EmailMessageTest {

    private static final String KEY = "alert-email/01900000-0000-7000-8000-00000000a001";

    @Test
    void aCompleteMessageKeepsItsParts() {
        EmailMessage message = new EmailMessage(KEY, "QC run rejected: Glucose (1-3s)", "body (test only)", "Lab head");

        assertThat(message.idempotencyKey()).isEqualTo(KEY);
        assertThat(message.subject()).isEqualTo("QC run rejected: Glucose (1-3s)");
        assertThat(message.body()).isEqualTo("body (test only)");
        assertThat(message.recipientRole()).isEqualTo("Lab head");
    }

    @Test
    void theKeyIsRequired() {
        assertThatThrownBy(() -> new EmailMessage(null, "subject", "body", "Lab head"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("idempotencyKey");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", "\n", "   "})
    void aBlankKeyIsRefused(String blank) {
        assertThatThrownBy(() -> new EmailMessage(blank, "subject", "body", "Lab head"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotencyKey");
    }

    @ParameterizedTest
    @ValueSource(strings = {"alert-email/1\nforged line", "alert-email/1\r", "alert-email/\u00001", "a\tb"})
    void aKeyWithAControlCharacterIsRefused(String key) {
        assertThatThrownBy(() -> new EmailMessage(key, "subject", "body", "Lab head"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotencyKey");
    }

    @Test
    void theRefusalNeverEchoesTheKey() {
        String key = "alert-email/planted-marker\n";
        assertThatThrownBy(() -> new EmailMessage(key, "subject", "body", "Lab head"))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain("planted-marker");
    }

    @Test
    void subjectBodyAndRoleAreRequired() {
        assertThatThrownBy(() -> new EmailMessage(KEY, null, "body", "Lab head"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("subject");
        assertThatThrownBy(() -> new EmailMessage(KEY, "subject", null, "Lab head"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("body");
        assertThatThrownBy(() -> new EmailMessage(KEY, "subject", "body", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("recipientRole");
    }

    @Test
    void twoMessagesWithTheSamePartsAreEqual() {
        assertThat(new EmailMessage(KEY, "subject", "body", "Director"))
                .isEqualTo(new EmailMessage(KEY, "subject", "body", "Director"))
                .isNotEqualTo(new EmailMessage(KEY + "0", "subject", "body", "Director"));
    }
}
