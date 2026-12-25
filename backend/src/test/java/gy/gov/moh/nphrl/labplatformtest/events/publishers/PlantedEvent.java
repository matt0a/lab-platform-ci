package gy.gov.moh.nphrl.labplatformtest.events.publishers;

import java.util.UUID;

/**
 * The event of the planted publishers of {@code PublishedEventsArchitectureTest} (code review of M2-U7, round 2,
 * finding 3). Each publisher is a file of its own, because the scan's text half counts calls per source file. None is a
 * bean; each is read as a class (its bytecode) and as a file (its text).
 */
public record PlantedEvent(UUID eventId) {

    /** The very same object (round 3): a method between the construction and the call is refused all the same. */
    public PlantedEvent same() {
        return this;
    }
}
