package gy.gov.moh.nphrl.labplatform.shared;

/**
 * Test support: the two values of {@link Provenance}, public, for the tests of other packages (main-application plan,
 * step M4.30). Main code cannot reach test sources, so this opens no door there.
 */
public final class Provenances {

    public static final Provenance REAL = Provenance.REAL;

    public static final Provenance SYNTHETIC = Provenance.SYNTHETIC;

    private Provenances() {}
}
