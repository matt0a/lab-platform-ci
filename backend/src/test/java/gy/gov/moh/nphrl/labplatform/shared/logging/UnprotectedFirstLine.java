package gy.gov.moh.nphrl.labplatform.shared.logging;

import org.slf4j.LoggerFactory;

/**
 * Section 0 of the unprotected control (Amendment 22, unit M2-U2c): one ERROR on an application logger, holding
 * {@link SyntheticMarkers.IdentifierShaped#PATIENT}, written by {@link UnprotectedControlMain} before the application
 * starts, so before Spring Boot applies the control's own configuration. The child runs without the first logging
 * configuration's service descriptor, so logback's own default configuration prints the line with the code RAW. With
 * the descriptor, the first configuration would replace the code: {@link UnprotectedControlIT} asserts it raw, so the
 * child's promise to be unprotected from its first line on has a test (fault U1).
 */
@MarkerBoundary
final class UnprotectedFirstLine {

    /** The fixed wording before the code. */
    static final String WORDING = "Unprotected control, before the application starts: {}";

    private UnprotectedFirstLine() {}

    /** Writes the line. */
    static void write() {
        LoggerFactory.getLogger(UnprotectedFirstLine.class)
                .error(WORDING, SyntheticMarkers.IdentifierShaped.PATIENT.boundaryText());
    }
}
