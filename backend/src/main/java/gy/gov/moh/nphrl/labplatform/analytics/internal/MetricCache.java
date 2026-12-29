package gy.gov.moh.nphrl.labplatform.analytics.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * The metric cache (plan §2.8, step S2.4b). Only {@code results.*} metrics are cached; every other metric, {@code qc.*}
 * in particular, is loaded on every request (D29).
 *
 * <p><b>Staleness.</b> An entry's key holds the current {@code rollup_version} of each department the metric reads, and
 * those versions are read before the query. A recompute raises its department's version in its own transaction, so
 * once it has committed the next request looks under a new key and sees the new figures without waiting for the time
 * limit. A load during which a version changed may have read either state: it is returned to its caller but not stored.
 *
 * <p><b>Scoping.</b> The caller's visible departments are part of the key, so a result loaded for one scope is never
 * served to another, and a department the scope cannot see is refused before anything is loaded.
 *
 * <p><b>Size</b> (S2.5 review). The cache is bounded by an estimate of its memory ({@link #MAXIMUM_WEIGHT}, about 64 MB;
 * each entry weighs {@link #BASE_WEIGHT} plus {@link #POINT_WEIGHT} per series point or precision series), and callers
 * store only what many requests share: the metrics service stores preset periods (7, 30, 60, 90 days) and computes
 * custom periods without storing them, so a user cannot fill it with one-off ranges.
 */
@Component
class MetricCache {

    static final String CACHED_PREFIX = "results.";

    /** Backstop only: entries normally stop being used when a version changes. */
    static final Duration TIME_TO_LIVE = Duration.ofMinutes(5);

    /** Upper bound of the summed {@link #weigh estimates}: about 64 MB. */
    static final long MAXIMUM_WEIGHT = 64L * 1024 * 1024;

    /** Estimated bytes of one stored answer without series (key, records, boxed numbers). */
    static final int BASE_WEIGHT = 4 * 1024;

    /** Estimated bytes of one series point or precision series (key, label, days and a value with its records). */
    static final int POINT_WEIGHT = 1024;

    private final RollupService rollups;
    private final Cache<Key, Object> entries = Caffeine.newBuilder()
            .expireAfterWrite(TIME_TO_LIVE)
            .maximumWeight(MAXIMUM_WEIGHT)
            .weigher((Key key, Object value) -> weigh(value))
            .build();

    MetricCache(RollupService rollups) {
        this.rollups = rollups;
    }

    /**
     * The metric's value, from the cache or from {@code loader}.
     *
     * @param metric the metric's name, e.g. {@code results.volume}
     * @param parameters every other input of the metric in a canonical text form (test, range, grouping)
     * @param departments the departments the metric reads
     * @throws AccessDeniedException if the current scope cannot see one of {@code departments}
     * @throws IllegalStateException with no access scope (fail closed)
     */
    <T> T get(String metric, String parameters, Set<UUID> departments, Supplier<T> loader) {
        return get(metric, parameters, departments, true, loader);
    }

    /**
     * As {@link #get(String, String, Set, Supplier)}; with {@code store} false the value is never read from or written
     * to the cache (a one-off request, such as a custom period), but the scope is checked the same way.
     */
    @SuppressWarnings("unchecked")
    <T> T get(String metric, String parameters, Set<UUID> departments, boolean store, Supplier<T> loader) {
        Objects.requireNonNull(metric, "metric");
        Objects.requireNonNull(parameters, "parameters");
        AccessContext access = AccessContextHolder.require();
        if (departments.isEmpty() || !departments.stream().allMatch(access::canSeeDepartment)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        if (!store || !metric.startsWith(CACHED_PREFIX)) {
            return loader.get();
        }
        Map<UUID, Long> versions = rollups.versions(departments);
        Key key = new Key(
                metric, parameters, Set.copyOf(departments), access.allDepartments(), access.departmentIds(), versions);
        Object cached = entries.getIfPresent(key);
        if (cached != null) {
            return (T) cached;
        }
        T loaded = loader.get();
        if (loaded != null && versions.equals(rollups.versions(departments))) {
            entries.put(key, loaded);
        }
        return loaded;
    }

    /** How many loads are stored at the moment. */
    int storedEntries() {
        entries.cleanUp();
        return entries.asMap().size();
    }

    /** The summed weight of the stored loads, after pending evictions ran. */
    long weightedSize() {
        entries.cleanUp();
        return entries.policy().eviction().orElseThrow().weightedSize().orElseThrow();
    }

    /** The estimated memory of one stored value, in bytes. */
    static int weigh(Object value) {
        if (value instanceof MetricResponse response) {
            List<MetricResponse.QcPrecision> precision = response.value().qcPrecision();
            long points = response.series().size() + (precision == null ? 0 : precision.size());
            return (int) Math.min(Integer.MAX_VALUE, BASE_WEIGHT + points * POINT_WEIGHT);
        }
        return BASE_WEIGHT;
    }

    /**
     * @param allDepartments and {@code visible}: what the caller's scope can see
     * @param versions the departments' rollup versions, read before the query
     */
    private record Key(
            String metric,
            String parameters,
            Set<UUID> departments,
            boolean allDepartments,
            Set<UUID> visible,
            Map<UUID, Long> versions) {}
}
