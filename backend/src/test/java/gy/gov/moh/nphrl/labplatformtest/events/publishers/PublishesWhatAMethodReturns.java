package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Round 3: a method of the construction that returns the very same object. Refused all the same: the instructions do
 * not follow what a method returns, so any call after the construction is refused, whatever it returns.
 */
class PublishesWhatAMethodReturns {

    private ApplicationEventPublisher publisher;

    void publish() {
        publisher.publishEvent(new PlantedEvent(UUID.randomUUID()).same());
    }
}
