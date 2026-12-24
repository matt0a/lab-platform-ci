package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link AmrKpiLookup}: exactly one KPI by metric and specimen, or the test fails (plan S3b.15, U1b). */
class AmrKpiLookupTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Microbiology's five KPIs as a dashboard answer lists them (only the fields the lookup reads). */
    private static final JsonNode KPIS = JSON.readTree("""
            [
              { "metric": "amr.cultures", "label": "Cultures", "specimen": null },
              { "metric": "amr.positivity", "label": "Culture positivity", "specimen": null },
              { "metric": "amr.positivity", "label": "Blood-culture positivity", "specimen": "BLOOD" },
              { "metric": "amr.contamination", "label": "Blood-culture contamination" },
              { "metric": "amr.priority_resistance", "label": "Priority resistance", "specimen": null }
            ]
            """);

    @Test
    void findsTheOneKpiWithTheMetricAndSpecimen() {
        assertThat(AmrKpiLookup.kpi(KPIS, "amr.positivity", "BLOOD")
                        .get("label")
                        .asString())
                .isEqualTo("Blood-culture positivity");
        assertThat(AmrKpiLookup.kpi(KPIS, "amr.positivity", null).get("label").asString())
                .as("a null specimen matches the KPI whose specimen is null")
                .isEqualTo("Culture positivity");
        assertThat(AmrKpiLookup.kpi(KPIS, "amr.contamination", null)
                        .get("label")
                        .asString())
                .as("a missing specimen reads as null")
                .isEqualTo("Blood-culture contamination");
    }

    @Test
    void failsWhenNoKpiMatches() {
        assertThatThrownBy(() -> AmrKpiLookup.kpi(KPIS, "amr.positivity", "URINE"))
                .isInstanceOf(AssertionError.class)
                .hasMessage("Expected exactly one KPI amr.positivity/URINE, found 0.");
        assertThatThrownBy(() -> AmrKpiLookup.kpi(KPIS, "amr.contamination", "BLOOD"))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> AmrKpiLookup.kpi(KPIS, "amr.top_organisms", null))
                .isInstanceOf(AssertionError.class)
                .hasMessage("Expected exactly one KPI amr.top_organisms, found 0.");
    }

    @Test
    void failsWhenTwoKpisMatch() {
        JsonNode twice = JSON.readTree("""
                [
                  { "metric": "amr.positivity", "specimen": "BLOOD" },
                  { "metric": "amr.positivity", "specimen": "BLOOD" },
                  { "metric": "amr.positivity", "specimen": null }
                ]
                """);
        assertThatThrownBy(() -> AmrKpiLookup.kpi(twice, "amr.positivity", "BLOOD"))
                .isInstanceOf(AssertionError.class)
                .hasMessage("Expected exactly one KPI amr.positivity/BLOOD, found 2.");
        assertThat(AmrKpiLookup.kpi(twice, "amr.positivity", null)
                        .get("specimen")
                        .isNull())
                .isTrue();
    }
}
