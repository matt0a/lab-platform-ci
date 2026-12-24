package gy.gov.moh.nphrl.labplatform.ai;

/**
 * Asks an AI service one question (plan M2.14, the AI provider port).
 *
 * <p><b>Shelved.</b> The AI assistant is out of the platform (D110). This interface has no implementation in the
 * application and no bean, so nothing can call a service through it. Building an adapter needs the Director's approval
 * (D45) and a plan of its own; until then the only implementation is the scripted one in the tests.
 *
 * <p>An implementation sends only what the request holds (a question and aggregate figures, never a patient identifier)
 * and returns the service's answer as text. It may throw a {@link RuntimeException} when the service does not answer;
 * the caller decides what the user sees.
 */
public interface AiProvider {

    AiReply ask(AiRequest request);
}
