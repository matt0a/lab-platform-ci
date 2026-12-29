package gy.gov.moh.nphrl.labplatform.files;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.12): a public type in the files module's base
 * package that is not part of the port, so the rule "other modules use only {@link ObjectStore}, {@link ObjectKey},
 * {@link StoredObject} and {@link CorruptObjectException}" is proved to catch more than {@code internal} types. Never
 * called.
 */
public final class PlantedFilesType {

    private PlantedFilesType() {}

    public static String planted() {
        return "architecture fixture";
    }
}
