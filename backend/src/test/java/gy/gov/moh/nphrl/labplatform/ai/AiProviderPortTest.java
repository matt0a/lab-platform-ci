package gy.gov.moh.nphrl.labplatform.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The AI provider port with the scripted adapter only (plan M2.14): no test here, or anywhere, contacts an AI service.
 * The port's shape (one method, {@code AiReply ask(AiRequest)}), a caller written against the port working with the
 * scripted adapter, the scripted adapter refusing an unscripted question, and the request and reply records' checks and
 * {@code toString()} (which never print the text).
 */
class AiProviderPortTest {

    /** A caller written against the port, as a future consumer would be. */
    static String answer(AiProvider provider, String question) {
        return provider.ask(new AiRequest(question)).text();
    }

    @Test
    void theScriptedAdapterAnswersInOrderAndRecordsEveryRequest() {
        ScriptedAiProvider provider = new ScriptedAiProvider("Volume rose by 12% on the previous 30 days.", "");

        assertThat(answer(provider, "How did Serology's test volume change over the last 30 days?"))
                .isEqualTo("Volume rose by 12% on the previous 30 days.");
        assertThat(answer(provider, "And the week before?")).isEmpty();

        assertThat(provider.requests())
                .extracting(AiRequest::question)
                .containsExactly(
                        "How did Serology's test volume change over the last 30 days?", "And the week before?");
        assertThat(provider.remaining()).isZero();
    }

    @Test
    void theScriptedAdapterRefusesAQuestionItHasNoReplyFor() {
        ScriptedAiProvider provider = new ScriptedAiProvider();

        assertThatThrownBy(() -> answer(provider, "How many QC rejections this week?"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ScriptedAiProvider.SCRIPT_EXHAUSTED);
        assertThat(provider.requests()).hasSize(1);
        assertThatThrownBy(() -> provider.ask(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void thePortIsOneMethodFromRequestToReply() throws NoSuchMethodException {
        assertThat(AiProvider.class.isInterface()).isTrue();
        List<Method> abstractMethods = Arrays.stream(AiProvider.class.getDeclaredMethods())
                .filter(method -> Modifier.isAbstract(method.getModifiers()))
                .toList();
        assertThat(abstractMethods).hasSize(1);
        Method ask = AiProvider.class.getMethod("ask", AiRequest.class);
        assertThat(ask.getReturnType()).isEqualTo(AiReply.class);
        assertThat(AiRequest.class.isRecord()).isTrue();
        assertThat(AiReply.class.isRecord()).isTrue();
    }

    @Test
    void aRequestAcceptsAPlainQuestionUpToTheLimit() {
        assertThat(new AiRequest("Positivity by week?\nFor Dengue NS1.\tOnly 2026.").question())
                .isEqualTo("Positivity by week?\nFor Dengue NS1.\tOnly 2026.");
        String longest = "q".repeat(AiRequest.MAX_LENGTH);
        assertThat(new AiRequest(longest).question()).hasSize(2000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t "})
    void aBlankRequestIsRefused(String question) {
        assertThatThrownBy(() -> new AiRequest(question))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AiRequest.BLANK);
    }

    @Test
    void aRequestThatIsTooLongOrHoldsAControlCharacterIsRefusedWithoutRepeatingIt() {
        assertThatThrownBy(() -> new AiRequest("q".repeat(AiRequest.MAX_LENGTH + 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AiRequest.TOO_LONG);
        assertThatThrownBy(() -> new AiRequest("Volume for P-7F3K9Q\u0000?"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AiRequest.CONTROL_CHARACTER)
                .message()
                .doesNotContain("7F3K9Q");
        assertThatThrownBy(() -> new AiRequest("a\rb")).hasMessage(AiRequest.CONTROL_CHARACTER);
        assertThatThrownBy(() -> new AiRequest(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void neitherRecordPrintsItsText() {
        assertThat(new AiRequest("Volume last week?")).hasToString("AiRequest[question=17 characters]");
        assertThat(new AiReply("About 40 a day.")).hasToString("AiReply[text=15 characters]");
        assertThatThrownBy(() -> new AiReply(null)).isInstanceOf(NullPointerException.class);
    }
}
