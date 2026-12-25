package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Round 3: a ternary between two constructions. Its two branches meet at a label a jump goes to, just before the call,
 * so which object arrives depends on the path: refused, though the last instruction is a constructor call.
 */
class PublishesOneOfTwoConstructions {

    private ApplicationEventPublisher publisher;

    void publish(boolean first) {
        publisher.publishEvent(first ? new PlantedEvent(UUID.randomUUID()) : new PlantedEvent(new UUID(0L, 0L)));
    }
}
