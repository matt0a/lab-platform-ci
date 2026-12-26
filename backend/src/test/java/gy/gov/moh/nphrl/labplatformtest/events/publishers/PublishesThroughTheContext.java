package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationContext;

/**
 * A publication whose call names {@code ApplicationContext}, a subtype of {@code ApplicationEventPublisher}: found by
 * the call target's type, not its name. Its argument is a {@code new} expression, so it is accepted and its type found.
 */
class PublishesThroughTheContext {

    private ApplicationContext context;

    void publish() {
        context.publishEvent(new PlantedEvent(UUID.randomUUID()));
    }
}
