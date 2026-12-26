package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Round 3, a positive control: a direct construction whose argument is computed by a lambda and a call. All of it
 * comes before the constructor call, which is the last instruction before {@code publishEvent}: accepted, as
 * {@code PlantedEvent}.
 */
class PublishesAConstructionWithComputedArguments {

    private ApplicationEventPublisher publisher;

    void publish() {
        Supplier<UUID> ids = UUID::randomUUID;
        publisher.publishEvent(new PlantedEvent(ids.get()));
    }
}
