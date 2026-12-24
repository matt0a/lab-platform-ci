package gy.gov.moh.nphrl.labplatform.privacyplantedconsumer;

import gy.gov.moh.nphrl.labplatform.privacyplantedapi.PlantedApi;

/**
 * Uses {@code PlantedApi}'s public nested summaries from another package, as another module would (code review round 1
 * of unit M4-C2, finding 2). Never called.
 */
final class PlantedApiConsumer {

    private PlantedApiConsumer() {}

    static long total(PlantedApi.Summary summary, PlantedApi.Level1.Level2 nested) {
        return summary.count() + nested.count();
    }
}
