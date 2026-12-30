package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** {@link ReportingPeriods} with the metric endpoints' own parser ({@link ReportingPeriod}) and "today". */
@Component
class ReportingPeriodsAdapter implements ReportingPeriods {

    private final MetricsService metrics;
    private final Clock clock;

    ReportingPeriodsAdapter(MetricsService metrics, ObjectProvider<Clock> clock) {
        this.metrics = metrics;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public Period parse(String range, String from, String to, List<FieldError> errors) {
        Objects.requireNonNull(errors, "errors");
        ReportingPeriod period = ReportingPeriod.parse(range, from, to, metrics.today(), errors);
        return period == null
                ? null
                : new Period(period.preset(), period.windows().current());
    }

    @Override
    public Instant now() {
        return clock.instant();
    }
}
