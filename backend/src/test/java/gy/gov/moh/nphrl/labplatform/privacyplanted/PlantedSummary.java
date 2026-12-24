package gy.gov.moh.nphrl.labplatform.privacyplanted;

/**
 * Planted violation of {@code PrivacyArchitectureTest}'s type rule (plan M4.8a): a public summary type of a listed
 * package's API with a raw count, read by another class ({@link PlantedSummaryReader}), as a public {@code analytics}
 * summary read by an {@code exports} class would be. Never instantiated.
 *
 * @param count a raw count of people: refused
 */
public record PlantedSummary(long count) {}
