package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Code review of M2-U7, round 3: a construction followed by a member call publishes what the call returns, here a
 * {@code String}. The text sees {@code new PlantedEvent(}; the instructions see the {@code toString} call last.
 */
class PublishesAConstructionThenAMemberCall {

    private ApplicationEventPublisher publisher;

    void publish() {
        publisher.publishEvent(new PlantedEvent(UUID.randomUUID()).toString());
    }
}
