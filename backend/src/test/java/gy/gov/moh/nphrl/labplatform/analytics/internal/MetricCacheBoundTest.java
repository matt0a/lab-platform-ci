package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Point;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Value;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The metric cache's size bound (S2.5 review, privacy 1), without Spring: entries are weighed by their series length,
 * the summed weight never exceeds about 64 MB however many large answers are stored, and a load that is not to be
 * stored is never stored or served from the cache.
 */
class MetricCacheBoundTest {

    private static final UUID DEPARTMENT = UUID.fromString("01900000-0000-7000-8000-000000000102");

    private final RollupService rollups = mock(RollupService.class);
    private final MetricCache cache = new MetricCache(rollups);

    MetricCacheBoundTest() {
        when(rollups.versions(any())).thenReturn(Map.of(DEPARTMENT, 1L));
    }

    @Test
    void anAnswerWeighsMoreTheLongerItsSeries() {
        assertThat(MetricCache.MAXIMUM_WEIGHT).isEqualTo(64L * 1024 * 1024);
        assertThat(MetricCache.weigh(answer(0))).isEqualTo(MetricCache.BASE_WEIGHT);
        assertThat(MetricCache.weigh(answer(366))).isEqualTo(MetricCache.BASE_WEIGHT + 366 * MetricCache.POINT_WEIGHT);
        assertThat(MetricCache.weigh("anything else")).isEqualTo(MetricCache.BASE_WEIGHT);
    }

    @Test
    void manyLargeStoredAnswersStayWithinTheWeightBound() {
        AccessContextHolder.runInSystemScope("cache-test", () -> {
            for (int i = 0; i < 400; i++) {
                MetricResponse large = answer(366);
                cache.get("results.volume", "custom-" + i, Set.of(DEPARTMENT), true, () -> large);
            }
        });

        assertThat(cache.weightedSize()).isPositive().isLessThanOrEqualTo(MetricCache.MAXIMUM_WEIGHT);
        assertThat(cache.storedEntries())
                .as("400 answers of 366 points weigh about 148 MB, so some were evicted")
                .isLessThan(400);
    }

    @Test
    void aLoadNotToBeStoredIsNeitherStoredNorServedFromTheCache() {
        AtomicInteger loads = new AtomicInteger();
        AccessContextHolder.runInSystemScope("cache-test", () -> {
            for (int i = 0; i < 3; i++) {
                cache.get("results.volume", "same", Set.of(DEPARTMENT), false, () -> {
                    loads.incrementAndGet();
                    return answer(30);
                });
            }
            assertThat(cache.storedEntries()).isZero();
            cache.get("results.volume", "same", Set.of(DEPARTMENT), true, () -> {
                loads.incrementAndGet();
                return answer(30);
            });
            cache.get("results.volume", "same", Set.of(DEPARTMENT), true, () -> {
                loads.incrementAndGet();
                return answer(30);
            });
        });

        assertThat(loads)
                .as("three unstored loads, then one stored load served once from the cache")
                .hasValue(4);
        assertThat(cache.storedEntries()).isEqualTo(1);
    }

    private static MetricResponse answer(int points) {
        LocalDate day = LocalDate.of(2026, 1, 1);
        Range range = new Range(day, day.plusDays(points), points + 1L, Instant.EPOCH, Instant.EPOCH, null);
        List<Point> series = new ArrayList<>();
        for (int i = 0; i < points; i++) {
            series.add(new Point(day.plusDays(i).toString(), null, day, day, Value.ofCount(i)));
        }
        return new MetricResponse(
                "results.volume", "serology", null, range, null, day, "day", Value.ofCount(points), null, null, series);
    }
}
