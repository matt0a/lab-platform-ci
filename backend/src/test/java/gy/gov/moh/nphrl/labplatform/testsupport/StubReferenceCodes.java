package gy.gov.moh.nphrl.labplatform.testsupport;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A test-only {@link ReferenceCodes} that maps nothing (main-application plan, stage 6, step M6.8a): every outside value
 * is {@link ReferenceCodes.Resolution.Unmapped}, no platform code has an outside code, and there is no current map
 * release. For later plans' unit tests (in other packages), which construct it directly; a unit's final gate runs
 * against the real implementation, never this stub. A plain public class with no Spring stereotype, so
 * {@code TestSourceStereotypesTest} (no component in the test sources) holds. It reads no database and logs nothing.
 */
public final class StubReferenceCodes implements ReferenceCodes {

    @Override
    public Resolution resolve(CodeKind kind, CodeSystem system, String externalValue) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(system, "system");
        return new Resolution.Unmapped();
    }

    @Override
    public Optional<String> external(CodeKind kind, CodeSystem system, String platformCode) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(system, "system");
        return Optional.empty();
    }

    /** No release: the stub maps nothing, so no release could have mapped a value. */
    @Override
    public UUID currentMapRelease() {
        return null;
    }
}
