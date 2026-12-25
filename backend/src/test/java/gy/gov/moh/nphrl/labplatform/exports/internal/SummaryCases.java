package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assertj.core.api.Assertions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The shared PDF summary case file (plan S3.10, decision 5), {@code src/test/resources/pdf/summary-cases.json}, read
 * relative to the Maven module ({@code backend/}) as {@link D51Lists} reads its lists, and its inputs turned into the
 * public analytics records the summary classes take. The file is the reference built from the real frontend; it is
 * only read here, never written.
 *
 * <p>How the API-shaped JSON maps to the U1a records. Some fields are <b>ignored</b>: the records do not carry them and
 * the dashboard's tile, table and line rules do not read them, so nothing checks them: {@code from}, {@code to} and
 * {@code preset} of a range; the API's rate {@code lowConfidence} (the states derive it from the denominator, as the
 * tiles do); a duration's {@code negative} and {@code unreleased}; QC {@code reviewClosed}; and the trend case's
 * {@code testName}. Every other field is either copied into a record or <b>checked</b>, as listed below
 * ({@code qcPrecision}/{@code qcViolations} null, the KPI's own ranges, a QC section's availability, the specimen,
 * the volume's day coverage, the week grouping and every week's days):
 *
 * <ul>
 *   <li>{@code range}, {@code previousRange} ({@code MetricRange}) to {@link DashboardSummaries.Range}: {@code firstDay},
 *       {@code lastDay}, {@code days}.
 *   <li>{@code MetricValue} to {@link DashboardSummaries.Value}: {@code count}; {@code rate} to {@code Rate}
 *       (numerator, denominator, rate, lower, upper); {@code duration} to {@code Duration} ({@code n},
 *       {@code minutes}); {@code qcStatus} to {@code QcStatus} (runs, accepted, warning, rejected, reviewOpen).
 *       {@code qcPrecision} and {@code qcViolations} are checked to be null.
 *   <li>A {@code DashboardKpi} to {@link DashboardSummaries.Kpi}: metric, label, test, compare and ci as they are;
 *       {@code dataFrom}, {@code value} and {@code previous} from {@code result} for {@code results.*} ({@code previous}
 *       only when {@code compare}); for {@code qc.*} {@code qcState} is {@code qc.state} and {@code value} is
 *       {@code qc.result.value} when the section is available. The result's own {@code range} must equal the case's
 *       {@code range}, and its {@code previousRange}, when present, the case's {@code previousRange} (the summary
 *       carries them once, at its top level).
 *   <li>An {@code amr} KPI to {@link AmrSummaries.Kpi}: metric, label, the file's {@code specimen} (equal to the
 *       answer's when both are set), and the one figure of the metric; {@code amr.facility} gives the "facility chosen"
 *       flag the tiles' advice reads.
 *   <li>A volume case's short form to {@link DashboardSummaries.Volume}: the run-length {@code dailyCounts} expanded to
 *       one {@code Day} per day from {@code from} to {@code to}, {@code dataFrom} as it is, the dashboard's chart title.
 *   <li>A trend case to {@link DashboardSummaries.Trend}: {@code kind}, the chart's {@code title} and {@code ci}, the
 *       {@code seriesName}, the P90 legend name for turnaround, {@code result.value} as {@code total},
 *       {@code p90.value} as {@code p90Total}, and one {@code Week} per {@code result.series} point ({@code key} as the
 *       Monday, its {@code firstDay} and {@code lastDay}, which must be present as the adapter requires them, its value,
 *       and the {@code p90} series point with the same key). The grouping is checked to be {@code week}.
 *       {@code testName} is ignored: the dashboard reads it only when there is no series name.
 * </ul>
 *
 * <p>Before comparing, every test checks that each {@code expected} block (and each AMR tile, volume row, volume note
 * and trend row in it) has exactly its kind's field names ({@link #assertFields}), so a missing expected field can never
 * read as null and pass.
 */
final class SummaryCases {

    /**
     * The dashboard's legend name of the turnaround P90 line ({@code P90_NAME},
     * {@code frontend/src/components/charts/turnaroundChart.ts}), as {@code DashboardSummaries.Trend} carries it for a
     * turnaround trend; the case file does not carry it.
     */
    static final String P90_SERIES_NAME = "90th percentile (P90)";

    /**
     * The case counts of the file: 101 as built (plan S3.10, decision 5), plus three from the U1b review (ee71525: two
     * test-count cases and one weekly volume case), plus three AMR cases from S3b.15 U1b (culture positivity over every
     * specimen: narrow, low confidence at 29, none performed): 107 cases. S3b.13 U6a adds the antibiogram's 46 (12 cell
     * texts, 7 note sentences, 9 short-range lines, 5 split captions, 2 sources lines, 4 empty texts, 3 empty panel
     * texts and 4 organism names): 153 cases. The U6 review (part one) adds 20 so every text the PDF shares with the
     * screen is a case: 7 fixed texts, 4 AWaRe words, 9 whole notes: 173 cases.
     */
    static final Map<String, Integer> PLANNED_COUNTS =
            Map.of("kpi", 40, "qc", 10, "amr", 11, "number", 20, "volume", 13, "trend", 13, "antibiogram", 66);

    /** The field names of each expected block, per kind (decision 5, "KPI expected" and the volume and trend shapes). */
    static final Set<String> KPI_FIELDS = Set.of(
            "value",
            "valueText",
            "lowConfidence",
            "lowConfidenceNote",
            "interval",
            "change",
            "changeText",
            "previousKnown",
            "previousText");

    static final Set<String> INTERVAL_FIELDS = Set.of("lower", "upper");

    static final Set<String> QC_FIELDS = Set.of("qc", "badge", "headline", "lines");

    static final Set<String> AMR_FIELDS = Set.of("tiles");

    static final Set<String> AMR_TILE_FIELDS =
            Set.of("label", "state", "headline", "lines", "interval", "lowConfidence", "lowConfidenceNote");

    static final Set<String> NUMBER_FIELDS = Set.of("text");

    static final Set<String> VOLUME_FIELDS = Set.of("rows", "notes", "chart");

    /** The plotted points of a volume case ({@code expected.chart}), pinned from the frontend (U2-3). */
    static final Set<String> CHART_FIELDS = Set.of("bucket", "points");

    static final Set<String> POINT_FIELDS = Set.of("date", "count", "marker");

    static final Set<String> VOLUME_ROW_FIELDS = Set.of("first", "last", "kind", "knownDays", "count");

    static final Set<String> VOLUME_NOTE_FIELDS = Set.of("kind", "text");

    static final Set<String> TREND_FIELDS = Set.of("state", "reason", "emptyText", "periodLine", "rows");

    static final Set<String> POSITIVITY_ROW_FIELDS =
            Set.of("monday", "kind", "days", "n", "positive", "rate", "interval", "lowConfidence");

    static final Set<String> TURNAROUND_ROW_FIELDS = Set.of("monday", "kind", "days", "n", "median", "p90");

    /**
     * The field names of an antibiogram case's {@code expected} block, by its {@code input.fn} (S3b.13 U6a), and of one
     * cell as the API returns it.
     */
    static final Map<String, Set<String>> ANTIBIOGRAM_FIELDS = Map.ofEntries(
            Map.entry("cellText", Set.of("lines", "muted")),
            Map.entry("noteSentences", Set.of("sentences")),
            Map.entry("shortRangeLine", Set.of("text")),
            Map.entry("captionSuffixes", Set.of("suffixes")),
            Map.entry("sourcesLine", Set.of("text")),
            Map.entry("emptyText", Set.of("text")),
            Map.entry("groupEmptyText", Set.of("runs")),
            Map.entry("organismRuns", Set.of("runs")),
            Map.entry("fixedText", Set.of("text")),
            Map.entry("awareWord", Set.of("text")),
            Map.entry("note", Set.of("text")));

    static final Set<String> ANTIBIOGRAM_CELL_FIELDS =
            Set.of("antibiotic", "state", "tested", "susceptible", "intermediate", "resistant", "susceptibleShare");

    /**
     * Fails at once unless {@code node} is an object with exactly {@code names} as its field names (a missing field
     * would otherwise read as null and could pass a null comparison).
     */
    static void assertFields(JsonNode node, Set<String> names, String what) {
        Assertions.assertThat(node).as("%s: an object", what).isNotNull();
        Assertions.assertThat(node.isObject()).as("%s: an object", what).isTrue();
        Assertions.assertThat(node.propertyNames())
                .as("%s: field names", what)
                .containsExactlyInAnyOrderElementsOf(names);
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Path FILE = Path.of("src/test/resources/pdf/summary-cases.json");

    private static JsonNode root;

    private SummaryCases() {}

    /** The file, parsed once. */
    static synchronized JsonNode file() {
        if (root == null) {
            try {
                root = JSON.readTree(Files.readString(FILE, StandardCharsets.UTF_8));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        return root;
    }

    /** Every case of one kind, in file order. */
    static List<JsonNode> cases(String kind) {
        JsonNode list = file().get(kind);
        if (list == null || !list.isArray()) {
            throw new IllegalStateException("The case file has no list " + kind);
        }
        List<JsonNode> cases = new ArrayList<>();
        list.forEach(cases::add);
        return cases;
    }

    static String id(JsonNode entry) {
        return entry.get("id").asString();
    }

    // ---------------------------------------------------------------- plain values

    /** A text field, or null when it is missing or JSON null. */
    static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    static LocalDate date(JsonNode node, String field) {
        String text = text(node, field);
        return text == null ? null : LocalDate.parse(text);
    }

    static Double dbl(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asDouble();
    }

    static Long lng(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    static boolean bool(JsonNode node, String field) {
        return node.get(field).asBoolean();
    }

    static boolean isNull(JsonNode node) {
        return node == null || node.isNull();
    }

    // ---------------------------------------------------------------- analytics records

    static DashboardSummaries.Range range(JsonNode range) {
        return new DashboardSummaries.Range(date(range, "firstDay"), date(range, "lastDay"), lng(range, "days"));
    }

    static DashboardSummaries.Value value(JsonNode value) {
        if (isNull(value)) {
            return null;
        }
        if (!isNull(value.get("qcPrecision")) || !isNull(value.get("qcViolations"))) {
            throw new IllegalStateException("a case value holds qcPrecision or qcViolations, which Value cannot carry");
        }
        JsonNode rate = value.get("rate");
        JsonNode duration = value.get("duration");
        JsonNode qc = value.get("qcStatus");
        return new DashboardSummaries.Value(
                lng(value, "count"),
                isNull(rate)
                        ? null
                        : new DashboardSummaries.Rate(
                                lng(rate, "numerator"),
                                lng(rate, "denominator"),
                                dbl(rate, "rate"),
                                dbl(rate, "lower"),
                                dbl(rate, "upper")),
                isNull(duration) ? null : new DashboardSummaries.Duration(lng(duration, "n"), dbl(duration, "minutes")),
                isNull(qc)
                        ? null
                        : new DashboardSummaries.QcStatus(
                                lng(qc, "runs"),
                                lng(qc, "accepted"),
                                lng(qc, "warning"),
                                lng(qc, "rejected"),
                                lng(qc, "reviewOpen")));
    }

    /** A results or QC KPI case's {@code input.kpi}, as the U1a adapter copies it. */
    static DashboardSummaries.Kpi kpi(JsonNode input) {
        JsonNode kpi = input.get("kpi");
        String metric = text(kpi, "metric");
        boolean compare = bool(kpi, "compare");
        if (metric.startsWith("qc.")) {
            JsonNode qc = kpi.get("qc");
            String state = text(qc, "state");
            boolean available = !isNull(qc) && bool(qc, "available");
            if (available != "READY".equals(state)) {
                throw new IllegalStateException("a QC section is available exactly when its state is READY");
            }
            JsonNode result = isNull(qc) ? null : qc.get("result");
            DashboardSummaries.Value value = available && !isNull(result) ? value(result.get("value")) : null;
            return new DashboardSummaries.Kpi(
                    metric, text(kpi, "label"), text(kpi, "test"), compare, bool(kpi, "ci"), null, value, null, state);
        }
        JsonNode result = kpi.get("result");
        if (isNull(result)) {
            return new DashboardSummaries.Kpi(
                    metric, text(kpi, "label"), text(kpi, "test"), compare, bool(kpi, "ci"), null, null, null, null);
        }
        if (!range(result.get("range")).equals(range(input.get("range")))) {
            throw new IllegalStateException("the KPI's range differs from the dashboard's");
        }
        if (!isNull(result.get("previousRange"))
                && !range(result.get("previousRange")).equals(range(input.get("previousRange")))) {
            throw new IllegalStateException("the KPI's previous range differs from the dashboard's");
        }
        return new DashboardSummaries.Kpi(
                metric,
                text(kpi, "label"),
                text(kpi, "test"),
                compare,
                bool(kpi, "ci"),
                date(result, "dataFrom"),
                value(result.get("value")),
                compare ? value(result.get("previous")) : null,
                null);
    }

    /** An AMR case's {@code input.kpi.amr}, as {@code AmrSummariesAdapter} copies it. */
    static AmrSummaries.Kpi amrKpi(JsonNode input) {
        JsonNode kpi = input.get("kpi");
        JsonNode amr = kpi.get("amr");
        String fileSpecimen = text(kpi, "specimen");
        String answerSpecimen = text(amr, "specimen");
        if (fileSpecimen != null && answerSpecimen != null && !fileSpecimen.equals(answerSpecimen)) {
            throw new IllegalStateException("the KPI's specimen differs from the answer's");
        }
        String specimen = fileSpecimen != null ? fileSpecimen : answerSpecimen;
        JsonNode value = amr.get("value");
        String metric = text(amr, "metric");
        AmrSummaries.Count count = null;
        AmrSummaries.Rate rate = null;
        List<AmrSummaries.Phenotype> phenotypes = null;
        switch (metric) {
            case "amr.cultures" -> {
                List<AmrSummaries.Category> categories = new ArrayList<>();
                value.get("categories")
                        .forEach(category -> categories.add(
                                new AmrSummaries.Category(text(category, "category"), lng(category, "count"))));
                count = new AmrSummaries.Count(lng(value, "count"), categories);
            }
            case "amr.positivity", "amr.contamination" -> {
                JsonNode figures = value.get("rate");
                rate = new AmrSummaries.Rate(
                        lng(figures, "numerator"),
                        lng(figures, "denominator"),
                        dbl(figures, "rate"),
                        dbl(figures, "lower"),
                        dbl(figures, "upper"),
                        bool(figures, "lowConfidence"));
            }
            case "amr.priority_resistance" -> {
                phenotypes = new ArrayList<>();
                for (JsonNode share : value.get("phenotypes")) {
                    phenotypes.add(new AmrSummaries.Phenotype(
                            text(share, "phenotype"),
                            lng(share, "resistant"),
                            lng(share, "screened"),
                            lng(share, "notScreened"),
                            dbl(share, "share"),
                            dbl(share, "lower"),
                            dbl(share, "upper"),
                            bool(share, "tooFewIsolates")));
                }
            }
            default -> throw new IllegalStateException("an AMR metric the cases do not use: " + metric);
        }
        return new AmrSummaries.Kpi(metric, text(kpi, "label"), specimen, count, rate, phenotypes);
    }

    /** Whether an AMR case's answer is for one facility (the tiles' advice says "or facility" then). */
    static boolean facilityChosen(JsonNode input) {
        return text(input.get("kpi").get("amr"), "facility") != null;
    }

    /** An antibiogram cell exactly as the API returns it, as {@code AmrSummariesAdapter} copies it. */
    static AmrSummaries.AntibiogramCell antibiogramCell(JsonNode cell) {
        assertFields(cell, ANTIBIOGRAM_CELL_FIELDS, "an antibiogram cell");
        return new AmrSummaries.AntibiogramCell(
                text(cell, "antibiotic"),
                text(cell, "state"),
                lng(cell, "tested"),
                lng(cell, "susceptible"),
                lng(cell, "intermediate"),
                lng(cell, "resistant"),
                dbl(cell, "susceptibleShare"));
    }

    /**
     * The answer of {@code GET /api/v1/metrics/amr.antibiogram} as {@link AmrSummaries#antibiogram} carries it, field by
     * field (the {@code AmrSummariesAdapter} copy): the request's echo (metric, department, range, facility) left out.
     */
    static AmrSummaries.Antibiogram antibiogram(JsonNode answer) {
        List<AmrSummaries.AntibiogramPanel> panels = new ArrayList<>();
        for (JsonNode panel : answer.get("panels")) {
            List<AmrSummaries.AntibiogramLabelPart> parts = new ArrayList<>();
            panel.get("labelParts")
                    .forEach(part ->
                            parts.add(new AmrSummaries.AntibiogramLabelPart(text(part, "text"), bool(part, "italic"))));
            List<AmrSummaries.AntibiogramAntibiotic> antibiotics = new ArrayList<>();
            panel.get("antibiotics")
                    .forEach(antibiotic -> antibiotics.add(new AmrSummaries.AntibiogramAntibiotic(
                            text(antibiotic, "code"),
                            text(antibiotic, "name"),
                            text(antibiotic, "awareGroup"),
                            bool(antibiotic, "urineOnly"))));
            List<AmrSummaries.AntibiogramRow> rows = new ArrayList<>();
            for (JsonNode organism : panel.get("organisms")) {
                List<AmrSummaries.AntibiogramCell> cells = new ArrayList<>();
                organism.get("cells").forEach(cell -> cells.add(antibiogramCell(cell)));
                rows.add(new AmrSummaries.AntibiogramRow(
                        text(organism, "code"), text(organism, "name"), lng(organism, "firstIsolates"), cells));
            }
            panels.add(new AmrSummaries.AntibiogramPanel(
                    text(panel, "group"), text(panel, "label"), parts, antibiotics, rows));
        }
        return new AmrSummaries.Antibiogram(
                lng(answer, "minimumTested").intValue(),
                text(answer, "breakpoints"),
                text(answer, "awareEdition"),
                bool(answer, "illustrativePanel"),
                lng(answer, "unpanelledFirstIsolates"),
                lng(answer, "excludedNonUrine"),
                panels);
    }

    /** The names of the antibiotics an antibiogram answer's tables hold: the key's names, each once. */
    static java.util.Set<String> keyNames(AmrSummaries.Antibiogram antibiogram) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        if (antibiogram.panels().stream().allMatch(panel -> panel.organisms().isEmpty())) {
            return names; // no table, no key
        }
        antibiogram.panels().forEach(panel -> panel.antibiotics().forEach(antibiotic -> names.add(antibiotic.name())));
        return names;
    }

    /** A list of strings in order, JSON nulls kept as null. */
    static List<String> texts(JsonNode list) {
        List<String> texts = new ArrayList<>();
        list.forEach(item -> texts.add(item.isNull() ? null : item.asString()));
        return texts;
    }

    /** A volume case's period. */
    static DashboardSummaries.Range volumeRange(JsonNode input) {
        LocalDate from = date(input, "from");
        LocalDate to = date(input, "to");
        return new DashboardSummaries.Range(from, to, NumberText.inclusiveDays(from, to));
    }

    /** A volume case's short form, expanded into the API's day series. */
    static DashboardSummaries.Volume volume(JsonNode input) {
        LocalDate from = date(input, "from");
        LocalDate to = date(input, "to");
        List<DashboardSummaries.Day> days = new ArrayList<>();
        LocalDate day = from;
        for (JsonNode run : input.get("dailyCounts")) {
            long count = lng(run, "count");
            for (long index = 0; index < lng(run, "days"); index++) {
                days.add(new DashboardSummaries.Day(day, count));
                day = day.plusDays(1);
            }
        }
        if (!day.equals(to.plusDays(1))) {
            throw new IllegalStateException("dailyCounts do not cover " + from + " to " + to);
        }
        return new DashboardSummaries.Volume("Tests completed per day", date(input, "dataFrom"), days);
    }

    /** A trend case's period (the week-grouped answer's range). */
    static DashboardSummaries.Range trendRange(JsonNode input) {
        return range(input.get("result").get("range"));
    }

    /** A trend case, as the U1a adapter builds the trend from the week-grouped answers. */
    static DashboardSummaries.Trend trend(JsonNode input) {
        DashboardSummaries.TrendKind kind = DashboardSummaries.TrendKind.valueOf(text(input, "kind"));
        JsonNode chart = input.get("chart");
        JsonNode result = input.get("result");
        JsonNode p90 = input.get("p90");
        if (!"week".equals(text(result, "groupBy"))) {
            throw new IllegalStateException("a trend case is not grouped by week");
        }
        Map<String, JsonNode> p90ByKey = new HashMap<>();
        if (!isNull(p90)) {
            p90.get("series").forEach(point -> p90ByKey.put(text(point, "key"), point.get("value")));
        }
        List<DashboardSummaries.Week> weeks = new ArrayList<>();
        for (JsonNode point : result.get("series")) {
            String key = text(point, "key");
            weeks.add(new DashboardSummaries.Week(
                    LocalDate.parse(key),
                    date(point, "firstDay"),
                    date(point, "lastDay"),
                    value(point.get("value")),
                    value(p90ByKey.get(key))));
        }
        return new DashboardSummaries.Trend(
                kind,
                text(chart, "title"),
                text(input, "seriesName"),
                kind == DashboardSummaries.TrendKind.TURNAROUND ? P90_SERIES_NAME : null,
                bool(chart, "ci"),
                value(result.get("value")),
                isNull(p90) ? null : value(p90.get("value")),
                weeks);
    }
}
