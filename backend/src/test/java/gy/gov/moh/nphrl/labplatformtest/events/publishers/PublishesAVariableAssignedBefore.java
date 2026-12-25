package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/** Round 3: a construction assigned to a variable on the line before, then the variable passed: refused. */
class PublishesAVariableAssignedBefore {

    private ApplicationEventPublisher publisher;

    void publish() {
        PlantedEvent event = new PlantedEvent(UUID.randomUUID());
        publisher.publishEvent(event);
    }
}
