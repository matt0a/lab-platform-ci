package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;

/**
 * {@code publishEvent} as a method reference with explicit type arguments (code review of M2-U7, round 2, finding 3):
 * valid Java, which the text pattern of round 1 did not read. The bytecode holds the same reference as without them.
 */
class PublishesByTypedReference {

    private ApplicationEventPublisher publisher;

    Consumer<Object> publisher() {
        return publisher::<Object>publishEvent;
    }
}
