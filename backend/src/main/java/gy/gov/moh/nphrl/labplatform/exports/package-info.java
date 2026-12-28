/**
 * Exports module (plan §2.2, step S3.1): de-identified CSV and Excel exports of every result one department received over
 * a dashboard period, {@code GET /api/v1/exports/{format}} with {@code EXPORT}. Public API: the
 * {@link gy.gov.moh.nphrl.labplatform.exports.ExportGenerated} event, which the audit log records as
 * {@code EXPORT_CREATED}.
 *
 * <p>The file holds only the allow-listed columns of {@code internal.ExportColumn}: never a patient code, an accession
 * number, a user, a corrective action or free text. The rows, their count and the Excel summary come from one
 * REPEATABLE READ snapshot; the summary's figures are computed from the exported rows through the analytics module's
 * {@link gy.gov.moh.nphrl.labplatform.analytics.ResultSummary} (no copied formulas), and the period follows
 * {@link gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods}, so both mean what they mean on the dashboard.
 *
 * <p><b>Microbiology cultures</b> (step S3b.12, D50). A department whose dashboard is an AMR dashboard gets its own
 * layout ({@code internal.CultureColumn}): one row per culture with up to three isolates, optionally for one facility,
 * de-identified (no patient code, accession number, user, free text, age band, region or other-specimen site). Its
 * Excel summary holds the Microbiology dashboard's own figures for the same period and facility, from the analytics
 * module's {@link gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries} in the export's snapshot (no AMR formula is
 * copied here). Figures only (D51): no text names, ranks or recommends an antibiotic. The audit entry records the
 * facility filter.
 *
 * <p><b>PDF summary</b> (step S3.10, {@code format=pdf}). Two A4 pages of the dashboard's own key figures and the tables
 * behind them, without rows, for a results department through the analytics module's
 * {@link gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries} and for Microbiology through
 * {@link gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries}, in the export's snapshot (no formula is copied here; the
 * tile and table rules are pinned against the frontend by a shared case file). Written with Apache PDFBox and embedded
 * Public Sans; every drawn string passes one text gate; aggregates only, audited like every export, the row count being
 * the results or cultures the figures cover.
 */
package gy.gov.moh.nphrl.labplatform.exports;
