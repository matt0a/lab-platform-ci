package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/**
 * A file whose text and bytecode disagree: one publication in the bytecode, two {@code publishEvent(} in the text (a
 * method of its own of that name). The scan refuses a file whose text does not account for its bytecode exactly, so a
 * spelling the text does not read can never pass in silence.
 */
class DeclaresPublishEvent {

    private ApplicationEventPublisher publisher;

    void publishEvent(Object event) {}

    void publish() {
        publisher.publishEvent(new PlantedEvent(UUID.randomUUID()));
    }
}
