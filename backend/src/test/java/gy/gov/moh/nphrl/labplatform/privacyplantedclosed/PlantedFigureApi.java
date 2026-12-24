package gy.gov.moh.nphrl.labplatform.privacyplantedclosed;

/**
 * A planted public API interface of a listed package (privacy review of unit M4-C2, finding 1 (a)), shaped like
 * {@code analytics.DashboardSummaries}: no handler or writer reaches its records; the walk reaches them through its
 * public methods. One method returns a record with a raw count (refused), the other the control.
 */
public interface PlantedFigureApi {

    PlantedClosedTypes.RawSummary summarise();

    PlantedClosedTypes.ShownSummary shown();
}
