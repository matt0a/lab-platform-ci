package gy.gov.moh.nphrl.labplatform.privacyplanted;

/** Reads {@link PlantedSummary}'s raw count, as a file's content class would (plan M4.8a). Never called. */
final class PlantedSummaryReader {

    private PlantedSummaryReader() {}

    static String text(PlantedSummary summary) {
        return "" + summary.count();
    }
}
