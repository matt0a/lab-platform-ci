package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Round 3: a cast to {@code Object}. An upcast is no instruction: the object passed is the construction itself, so the
 * instructions accept it. The text refuses it (no {@code new} right after the parenthesis), so it is refused overall.
 */
class PublishesAnUpcastConstruction {

    private ApplicationEventPublisher publisher;

    void publish() {
        publisher.publishEvent((Object) new PlantedEvent(UUID.randomUUID()));
    }
}
