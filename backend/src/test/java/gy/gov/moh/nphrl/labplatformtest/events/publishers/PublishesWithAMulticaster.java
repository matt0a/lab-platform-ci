package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;

/**
 * A publication through the multicaster, which hands an event to the listeners without {@code publishEvent}: counted as
 * a publication, and refused (its argument is no {@code new} of a published record).
 */
class PublishesWithAMulticaster {

    private ApplicationEventMulticaster multicaster;

    void publish() {
        multicaster.multicastEvent(new PayloadApplicationEvent<>(this, new PlantedEvent(UUID.randomUUID())));
    }
}
