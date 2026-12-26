package gy.gov.moh.nphrl.labplatform.ai;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * The scripted {@link AiProvider} (plan M2.14, test sources only): it answers with the replies it was given, in order,
 * and records every request. It contacts nothing: no network, no key, no AI service (plan section 2, "No AI calls in
 * tests"). Asked once more than it has replies, it refuses, so a test cannot pass on an answer it did not script.
 */
public final class ScriptedAiProvider implements AiProvider {

    static final String SCRIPT_EXHAUSTED = "The scripted AI provider has no reply left.";

    private final Deque<AiReply> replies = new ArrayDeque<>();
    private final List<AiRequest> requests = new ArrayList<>();

    public ScriptedAiProvider(String... replies) {
        for (String reply : replies) {
            this.replies.addLast(new AiReply(reply));
        }
    }

    @Override
    public synchronized AiReply ask(AiRequest request) {
        Objects.requireNonNull(request, "request");
        requests.add(request);
        if (replies.isEmpty()) {
            throw new IllegalStateException(SCRIPT_EXHAUSTED);
        }
        return replies.removeFirst();
    }

    /** Every request asked so far, in order. */
    public synchronized List<AiRequest> requests() {
        return List.copyOf(requests);
    }

    /** How many scripted replies are left. */
    public synchronized int remaining() {
        return replies.size();
    }
}
