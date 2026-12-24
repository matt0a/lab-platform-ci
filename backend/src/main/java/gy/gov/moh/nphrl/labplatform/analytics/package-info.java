/**
 * Analytics module public API (plan §2.8). Step S2.1 adds the pure-Java statistics library that every named metric
 * uses; the definitions are the contract in the {@code lab-qc-statistics} skill.
 *
 * <ul>
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.Descriptive}: n, mean, sample SD (Welford) and CV%, from
 *       values or from rollup sums;
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval}: a rate with its Wilson score 95% interval;
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.Percentiles}: PostgreSQL {@code percentile_cont};
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison}: current and previous windows in Guyana
 *       calendar days, and the change between two periods;
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries} (step S3b.12): the Microbiology dashboard's AMR
 *       KPI row as plain public figure records, computed by the dashboard's own code in the caller's REPEATABLE READ
 *       transaction (the culture export's summary); no internal type crosses the module boundary. Step S3.10 adds
 *       {@code culturesByMonth} and its {@code Month} record (the PDF summary's cultures by month: {@code amr.cultures}
 *       grouped by month, as the metric endpoint answers it);
 *   <li>{@link gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries} (step S3.10): a results department's
 *       dashboard figures for the PDF summary as plain public records (the KPI row, the daily volume over every test
 *       with {@code dataFrom}, and the file's weekly trend chart: positivity, else turnaround with its P90), computed by
 *       the dashboard's own KPI loop and metric layer, uncached, in the caller's REPEATABLE READ transaction; the caller
 *       chooses no metric, test or grouping, and no internal type crosses the module boundary.
 * </ul>
 *
 * <p><b>Number type.</b> Results are {@code double} (boxed {@link java.lang.Double} where a value can be undefined),
 * chosen deliberately over {@link java.math.BigDecimal}: square roots and divisions are inexact in either type; the
 * API returns JSON numbers (binary doubles) anyway; PostgreSQL's {@code percentile_cont} itself works in
 * {@code double precision}, so matching it exactly needs doubles; and lab values (at most about 7 significant
 * digits) leave double's 15–17 digits far more precision than any display rounding needs. Where exactness changes
 * an answer, decimals are used internally: the mean of raw values comes from an exact decimal sum (so a mean of
 * exactly 0 is detected, and CV% is then undefined), and the rollup form evaluates
 * {@code n·Σx² − (Σx)²} exactly on the {@code numeric} sums, avoiding the cancellation that makes the textbook
 * formula unstable in floating point.
 *
 * <p><b>Never NaN or Infinity.</b> Every result is a record whose numeric components are either null (undefined,
 * suppressed or not representable as a finite double) or finite; the records' constructors enforce it. Inputs that
 * are not finite numbers are rejected with {@link java.lang.IllegalArgumentException}. Values are kept at full
 * precision: rounding happens only for display, in the frontend.
 *
 * <p>The statistics types have no Spring dependencies and hold no patient data: they see numbers only.
 *
 * <p><b>Daily rollups</b> (step S2.4a). {@code daily_result_stats} holds counts and sums per department, test, America/
 * Guyana day of {@code received_at} and patient region, recomputed from the raw results by
 * {@code internal.RollupService}. {@link gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness} says whether they are
 * complete; endpoints that read them call {@code requireReady()}, which answers 503
 * ({@link gy.gov.moh.nphrl.labplatform.analytics.StatisticsPreparingException}) while they are being built.
 *
 * <p><b>Keeping them current</b> (step S2.4b). {@code internal.RollupUpdateListener} recomputes a result's key after
 * the result committed, tracked by the event publication registry, so a failed or interrupted delivery is delivered
 * again ({@code internal.EventRegistryMaintenance}, and at restart). Every recompute raises its department's
 * {@code rollup_version}, which {@code internal.MetricCache} keeps in its keys; only {@code results.*} metrics are
 * cached. {@code GET /api/v1/projections/{eventId}} says whether one save has reached the figures.
 *
 * <p><b>Named metrics</b> (step S2.5). {@code internal.Metric} is the catalogue ({@code results.volume},
 * {@code results.positivity_rate}, {@code results.abnormal_rate}, {@code results.tat_median}, {@code results.tat_p90},
 * {@code qc.status}, {@code qc.violations}, {@code qc.precision}), served by {@code GET /api/v1/metrics/{metric}} and
 * {@code GET /api/v1/departments/{code}/dashboard} with {@code DASHBOARD_READ}. {@code results.*} read the rollups
 * (503 while they are built) and are cached; {@code qc.*} follow the QC readiness contract (503 for a standalone
 * read, a typed unavailable section in the dashboard) and are never cached (D29). {@code qc.precision} covers one QC
 * lot (one level) at a time and never pools.
 *
 * <p><b>Director hub</b> (step S2.10a). {@code GET /api/v1/hub} with {@code HUB_READ} shows every department side by
 * side through the same metric services (volume, configured positivity and median turnaround time with the change from
 * the previous period, and the QC status with the latest violation); 503 while the rollups are built, typed
 * unavailable QC sections while QC results are being prepared.
 *
 * <p><b>For the exports</b> (step S3.1). {@link gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods} parses a
 * period exactly as the metric endpoints do, and {@link gy.gov.moh.nphrl.labplatform.analytics.ResultSummary} computes
 * the {@code results.*} figures (volume, abnormal rate, positivity with its Wilson interval, turnaround median and P90)
 * from raw result rows with the statistics above, so an export's summary agrees with its own rows and, once the rollups
 * have caught up, with the dashboard.
 */
package gy.gov.moh.nphrl.labplatform.analytics;
