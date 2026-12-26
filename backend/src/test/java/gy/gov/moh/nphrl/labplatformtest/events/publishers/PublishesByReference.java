package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.List;
import org.springframework.context.ApplicationEventPublisher;

/** {@code publishEvent} as a method reference (code review of M2-U7, round 1): refused. */
class PublishesByReference {

    private ApplicationEventPublisher publisher;

    void publish(List<Object> events) {
        events.forEach(publisher::publishEvent);
    }
}
