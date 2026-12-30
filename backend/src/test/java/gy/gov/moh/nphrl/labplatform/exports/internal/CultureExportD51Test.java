package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * D51 over everything the culture export can write (plan S3b.12; privacy review follow-up 6), without a database: the
 * two shared word lists ({@code src/test/resources/d51/}, which the frontend tests read too) applied to every organism,
 * culture-result and specimen label of the current culture form (S3b.13 U1c: {@code culture.v3.schema.json}) and its
 * culture-result help text, with each susceptibility result's title equal to its reference name in
 * {@code antibiotics.json} (the titles themselves are names, scanned only on screen and in the PDF, D51 slots),
 * every facility name of {@code facilities.json}, and every constant text of both culture formats (headers, the
 * <i>Columns</i> sheet, every summary label, state and note, the facility line and the file names). The six pinned
 * phenotype meaning cells are the only texts allowed to name an agent (they name a kind of resistance, D71, D73): they
 * are left out by exact value, and the test proves they are the only ones that match.
 */
class CultureExportD51Test {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Pattern BANNED = D51Lists.pattern(D51Lists.BANNED_WORDS);
    private static final Pattern TREATMENT = D51Lists.pattern(D51Lists.TREATMENT_WORDS);

    private static final Period PERIOD =
            new Period("90d", Window.of(LocalDate.of(2026, 8, 24), LocalDate.of(2026, 11, 21)));

    @Test
    void theWiderListsHoldTheDecidedWords() {
        for (String agent : List.of("cefepime", "levofloxacin", "azithromycin", "doxycycline", "fosfomycin")) {
            assertThat(BANNED.matcher("Use " + agent).find()).as(agent).isTrue();
        }
        for (String advice : List.of(
                "You should wait",
                "Avoid this",
                "empiric cover",
                "first therapy",
                "a regimen",
                "drug of choice",
                "agent of choice")) {
            assertThat(TREATMENT.matcher(advice).find()).as(advice).isTrue();
        }
        // Word boundaries: words that only contain an advice word do not match.
        assertThat(TREATMENT.matcher("shoulder, unavoidable, choices").find()).isFalse();
    }

    /** The culture's current form version, as {@code micro.json} references it. */
    private static String currentCultureForm() throws IOException {
        for (JsonNode test : resource("/config/departments/micro.json").get("tests")) {
            if (test.get("code").asString().equals("culture")) {
                return test.get("formSchema").asString();
            }
        }
        throw new AssertionError("no culture test in micro.json");
    }

    @Test
    void noFormLabelOrFacilityNameTripsEitherList() throws IOException {
        JsonNode schema = resource("/config/" + currentCultureForm() + ".schema.json");
        List<String> texts = new ArrayList<>();
        labels(schema.at("/properties/isolates/items/properties/organism/x-enum-labels"), texts);
        labels(schema.at("/properties/category/x-enum-labels"), texts);
        labels(schema.at("/properties/specimen/x-enum-labels"), texts);
        assertThat(texts).as("organism, category and specimen labels").hasSizeGreaterThan(30);
        assertThat(texts).contains("No significant growth after 48 hrs");
        // S3.13 U2: the culture-result help text asks for a new sample on a possible contamination; it names no
        // antibiotic and gives no treatment, isolation or prescribing advice (D51, D71, D73, D75).
        String help = schema.at("/properties/category/description").asString();
        assertThat(help).contains("the report asks for the sample to be collected again");
        // S3b.13 U1c: the full option label, quoted like every option name.
        assertThat(help).contains("“Rejected, not cultured” means no culture was performed.");
        texts.add(help);
        // S3b.13 U1c: the antibiotic names are titles of the susceptibility results only, each equal to its reference
        // name; none of the scanned label paths holds one.
        java.util.Map<String, String> names = new java.util.LinkedHashMap<>();
        resource("/config/antibiotics.json")
                .get("antibiotics")
                .forEach(row ->
                        names.put(row.get("code").asString(), row.get("name").asString()));
        JsonNode results = schema.at("/properties/isolates/items/properties/susceptibility/properties");
        assertThat(results.propertyNames()).isNotEmpty();
        results.properties()
                .forEach(result -> assertThat(result.getValue().path("title").asString())
                        .as(result.getKey())
                        .isEqualTo(names.get(result.getKey())));
        for (JsonNode facility : resource("/config/facilities.json").get("facilities")) {
            texts.add(facility.get("name").asString());
        }

        assertThat(texts).noneMatch(text -> BANNED.matcher(text).find());
        assertThat(texts).noneMatch(text -> TREATMENT.matcher(text).find());
        // These labels and names are written to culture exports: the export-only check applies to them too.
        assertThat(texts).noneMatch(text -> D51Lists.EXPORT_ONLY.matcher(text).find());
    }

    /**
     * Code review round 3: the Columns sheet quotes the form's "Other organism" label by hand, so it must equal the
     * label of the culture form version the Microbiology config uses now; a relabelled form version fails here.
     */
    @Test
    void theColumnsSheetQuotesTheCurrentFormsOtherOrganismLabel() throws IOException {
        String formSchema = null;
        for (JsonNode test : resource("/config/departments/micro.json").get("tests")) {
            if (test.get("code").asString().equals("culture")) {
                formSchema = test.get("formSchema").asString();
            }
        }
        assertThat(formSchema).as("the culture test's current form version").isNotNull();
        String label = resource("/config/" + formSchema + ".schema.json")
                .at("/properties/isolates/items/properties/organism/x-enum-labels/OTHER_ORGANISM")
                .asString();
        java.util.regex.Matcher quoted = Pattern.compile(
                        "\"([^\"]+)\" means an organism that is not on the" + " laboratory's entry form list\\.")
                .matcher(CultureColumn.ISOLATE_1_ORGANISM.meaning());
        assertThat(quoted.find()).as("the Columns sentence").isTrue();
        assertThat(quoted.group(1)).isEqualTo(label).isEqualTo("Other organism (not on this list)");
    }

    /**
     * S3.13 U2: the Columns sheet's culture-result meanings are typed by hand, so they must equal the culture-result
     * labels of the form version the Microbiology config uses now (v3, "No significant growth after 48 hrs"), code
     * for code and in the form's order.
     */
    @Test
    void theColumnsSheetUsesTheCurrentFormsCultureResultLabels() throws IOException {
        String formSchema = null;
        for (JsonNode test : resource("/config/departments/micro.json").get("tests")) {
            if (test.get("code").asString().equals("culture")) {
                formSchema = test.get("formSchema").asString();
            }
        }
        // S3b.13 U1c: v3 keeps v2's culture-result labels.
        assertThat(formSchema).isEqualTo("forms/micro/culture.v3");
        JsonNode labels = resource("/config/" + formSchema + ".schema.json").at("/properties/category/x-enum-labels");
        List<CultureColumn.CodeMeaning> expected = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : labels.properties()) {
            expected.add(new CultureColumn.CodeMeaning(
                    entry.getKey(), entry.getValue().asString()));
        }

        assertThat(CultureColumn.CATEGORY_MEANINGS).isEqualTo(expected);
        assertThat(CultureColumn.CATEGORY_MEANINGS)
                .contains(new CultureColumn.CodeMeaning("NO_SIGNIFICANT_GROWTH", "No significant growth after 48 hrs"));
    }

    @Test
    void noConstantTextOfEitherFormatTripsEitherListBesideTheSixPhenotypeMeanings() throws IOException {
        Set<String> texts = new LinkedHashSet<>();
        for (CultureExportSummary.Heading heading : List.of(heading(null), heading("DEMO-B"))) {
            for (AmrSummaries.Summary figures : List.of(empty(), few(), many())) {
                texts.addAll(workbookTexts(heading, figures));
            }
            texts.add(heading.fileName("csv"));
            texts.add(heading.fileName("xlsx"));
        }
        texts.add(new String(csv(heading(null)), StandardCharsets.UTF_8));
        List<String> meanings = CultureColumn.PHENOTYPE_MEANINGS.stream()
                .map(CultureColumn.CodeMeaning::meaning)
                .toList();
        assertThat(texts).containsAll(meanings);
        // The notes, states and both facility lines were written, so the check covers them.
        assertThat(texts)
                .contains(
                        CultureExportSummary.HOW_COUNTED,
                        CultureExportSummary.MINIMUM,
                        CultureExportSummary.NO_CULTURES,
                        CultureExportSummary.NO_ISOLATES,
                        CultureExportSummary.TOO_FEW_ISOLATES,
                        "Fewer than 30 performed blood cultures: the interval is wide.",
                        "All facilities",
                        "Synthetic data, not for clinical use.",
                        CultureColumn.ISOLATE_1_ORGANISM.meaning(),
                        "DEMO-B – Demo Hospital B (made-up)");

        List<String> tripping = texts.stream()
                .filter(text ->
                        BANNED.matcher(text).find() || TREATMENT.matcher(text).find())
                .toList();
        assertThat(tripping)
                .as("only phenotype meaning cells may name an agent, and they give no advice")
                .isSubsetOf(meanings)
                .contains("VRE: vancomycin-resistant enterococcus");
        assertThat(meanings).noneMatch(meaning -> TREATMENT.matcher(meaning).find());

        // Export-only: clindamycin, methicillin and the carbapenems only inside the exact pinned meaning cells.
        List<String> namingAClass = texts.stream()
                .filter(text -> D51Lists.EXPORT_ONLY.matcher(text).find())
                .toList();
        assertThat(namingAClass)
                .as("only phenotype meaning cells may name clindamycin, methicillin or a carbapenem")
                .isSubsetOf(meanings)
                .containsExactlyInAnyOrder(
                        "CRE: carbapenemase or carbapenem resistance (carbapenem-resistant Enterobacterales)",
                        "MRSA: methicillin-resistant Staphylococcus aureus",
                        "ICR: inducible clindamycin resistance");
    }

    @Test
    void theExportOnlyPatternCatchesTheClassNamesTheSharedListsLeaveOut() {
        for (String text : List.of(
                "Inducible clindamycin resistance",
                "methicillin",
                "carbapenemase",
                "Carbapenem-resistant",
                "faropenem",
                "tebipenem")) {
            assertThat(D51Lists.EXPORT_ONLY.matcher(text).find()).as(text).isTrue();
        }
        assertThat(D51Lists.EXPORT_ONLY
                        .matcher("Klebsiella pneumoniae, CRE among Enterobacterales")
                        .find())
                .isFalse();
    }

    // ---- texts ----

    private static List<String> workbookTexts(CultureExportSummary.Heading heading, AmrSummaries.Summary figures)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CultureFileWriter writer = new CultureWriters().open(ExportFormat.XLSX, out)) {
            writer.begin(heading);
            writer.finish(new CultureExportSummary(heading, 0, figures));
        }
        List<String> texts = new ArrayList<>();
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            for (Sheet sheet : workbook) {
                texts.add(sheet.getSheetName());
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            texts.add(cell.getStringCellValue());
                        }
                    }
                }
            }
        }
        return texts;
    }

    private static byte[] csv(CultureExportSummary.Heading heading) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CultureFileWriter writer = new CultureWriters().open(ExportFormat.CSV, out)) {
            writer.begin(heading);
            writer.finish(new CultureExportSummary(heading, 0, empty()));
        }
        return out.toByteArray();
    }

    private static CultureExportSummary.Heading heading(String facility) {
        return new CultureExportSummary.Heading(
                "micro",
                "Microbiology",
                facility == null ? null : new CultureExportSummary.FacilityName(facility, "Demo Hospital B (made-up)"),
                PERIOD,
                Instant.parse("2026-11-21T14:00:00Z"));
    }

    /** No cultures: "No cultures" and "No isolates". */
    private static AmrSummaries.Summary empty() {
        return summary(0, 0, 0, phenotype("ESBL", 0, 0, 0), phenotype("CRE", 0, 0, 0), phenotype("MRSA", 0, 0, 0));
    }

    /** Few cultures: the low-confidence notes and "Too few isolates". */
    private static AmrSummaries.Summary few() {
        return summary(10, 3, 1, phenotype("ESBL", 1, 5, 1), phenotype("CRE", 0, 0, 2), phenotype("MRSA", 0, 1, 0));
    }

    /** Many cultures: rates and shares without notes. */
    private static AmrSummaries.Summary many() {
        return summary(
                80, 40, 5, phenotype("ESBL", 10, 40, 1), phenotype("CRE", 2, 40, 0), phenotype("MRSA", 6, 30, 0));
    }

    private static AmrSummaries.Summary summary(
            long cultures, long performed, long positive, AmrSummaries.Phenotype... phenotypes) {
        return new AmrSummaries.Summary(List.of(
                new AmrSummaries.Kpi(
                        "amr.cultures",
                        "Cultures",
                        null,
                        new AmrSummaries.Count(cultures, List.of(new AmrSummaries.Category("REJECTED", 0))),
                        null,
                        null),
                new AmrSummaries.Kpi("amr.positivity", "Positivity", "BLOOD", null, rate(positive, performed), null),
                new AmrSummaries.Kpi("amr.contamination", "Contamination", null, null, rate(0, performed), null),
                new AmrSummaries.Kpi("amr.priority_resistance", "Resistance", null, null, null, List.of(phenotypes))));
    }

    private static AmrSummaries.Rate rate(long numerator, long denominator) {
        WilsonInterval interval = WilsonInterval.of(numerator, denominator);
        return new AmrSummaries.Rate(
                numerator, denominator, interval.rate(), interval.lower(), interval.upper(), interval.lowConfidence());
    }

    private static AmrSummaries.Phenotype phenotype(String code, long resistant, long screened, long notScreened) {
        if (screened < 30) {
            return new AmrSummaries.Phenotype(code, resistant, screened, notScreened, null, null, null, true);
        }
        WilsonInterval share = WilsonInterval.of(resistant, screened);
        return new AmrSummaries.Phenotype(
                code, resistant, screened, notScreened, share.rate(), share.lower(), share.upper(), false);
    }

    private static void labels(JsonNode labels, List<String> texts) {
        assertThat(labels.isObject()).isTrue();
        for (Map.Entry<String, JsonNode> entry : labels.properties()) {
            texts.add(entry.getValue().asString());
        }
    }

    private static JsonNode resource(String path) throws IOException {
        try (InputStream in = CultureExportD51Test.class.getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return JSON.readTree(in);
        }
    }
}
