package gy.gov.moh.nphrl.labplatform.privacy;

/**
 * Which way a shown change between two periods goes ({@link ShownChange#direction()}), decided as the dashboard and
 * the PDF summary decide it today: a change that rounds to 0.0 at one decimal (or, from a small count, two equal counts)
 * is {@link #NONE}, "no change".
 */
public enum ChangeDirection {
    UP,
    DOWN,
    NONE
}
