package gy.gov.moh.nphrl.labplatformtest.events.twin;

import java.util.UUID;

/**
 * For {@code PublishedEventsArchitectureTest} (round 2, the reviewed list keyed by full names): a record with the same
 * simple name and a {@code String} component of the same name as the application's {@code SampleRegistered.priority},
 * in another package. The reviewed list names the application's record only, so this one's component is a finding.
 */
public record SampleRegistered(UUID eventId, String priority) {}
