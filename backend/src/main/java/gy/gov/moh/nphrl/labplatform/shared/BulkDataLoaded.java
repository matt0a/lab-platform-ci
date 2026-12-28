package gy.gov.moh.nphrl.labplatform.shared;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Department data was written or deleted in bulk, outside the per-record entry paths that publish their own events.
 * Today only the synthetic seed publishes it (plan S1.9/S1.10, after a run that wrote or reset rows).
 *
 * <p>Published <b>inside</b> the writing transaction, synchronously. Projections derived from raw rows (the daily
 * rollups of step S2.4a) invalidate their progress markers in that same transaction, so the invalidation commits or
 * rolls back with the data, and rebuild after it commits. Carries no data and no identifiers.
 *
 * @param source short kebab-case code of the writer, e.g. {@code seed}
 */
public record BulkDataLoaded(String source) {

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");

    public BulkDataLoaded {
        Objects.requireNonNull(source, "source");
        if (source.length() > 64 || !CODE.matcher(source).matches()) {
            throw new IllegalArgumentException("source must be a short kebab-case code");
        }
    }
}
