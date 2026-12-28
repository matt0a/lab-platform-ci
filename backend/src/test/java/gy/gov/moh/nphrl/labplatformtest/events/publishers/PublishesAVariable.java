package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import org.springframework.context.ApplicationEventPublisher;

/** An argument that is not a {@code new} expression: its type cannot be read from the text, so it is refused. */
class PublishesAVariable {

    private ApplicationEventPublisher publisher;

    void publish(Object event) {
        publisher.publishEvent(event);
    }
}
