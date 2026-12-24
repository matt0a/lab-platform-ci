package gy.gov.moh.nphrl.labplatform.privacy;

/**
 * What a shown change between two periods is measured in ({@link ShownChange#basis()}), as {@code KpiStates.describeChange}
 * and the dashboard's {@code kpiText.ts} decide it today.
 */
public enum ChangeBasis {

    /** A count against a previous count of at least {@value SmallCounts#SMALL_PREVIOUS_COUNT}: the change in percent. */
    PERCENT,

    /** A rate: the change in percentage points. */
    POINTS,

    /** A turnaround: the change in hours. */
    HOURS,

    /**
     * A count against a shown previous count below {@value SmallCounts#SMALL_PREVIOUS_COUNT}: "up from 12", the previous
     * count itself rather than a percent of it.
     */
    FROM_COUNT
}
