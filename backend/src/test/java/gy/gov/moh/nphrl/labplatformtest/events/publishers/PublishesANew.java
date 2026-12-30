package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/** The allowed form, the positive control: a {@code new} expression passed straight to {@code publishEvent}. */
class PublishesANew {

    private ApplicationEventPublisher publisher;

    void publish() {
        publisher.publishEvent(new PlantedEvent(UUID.randomUUID()));
    }
}
