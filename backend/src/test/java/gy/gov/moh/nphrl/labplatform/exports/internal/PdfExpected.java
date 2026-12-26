package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The PDF summary a test expects, built from the public API's own answers (plan S3.10, U1-4, U1-7, U1-18, U1-24,
 * U1-25): {@code GET /departments/{code}/dashboard} for the KPI row, {@code GET /metrics/results.volume?groupBy=day} for
 * the volume, the file chart's {@code GET /metrics/{metric}?groupBy=week} (and {@code results.tat_p90}) for the trend,
 * {@code GET /metrics/amr.cultures?groupBy=month} for Microbiology's months. The answers are turned into the analytics
 * records exactly as the shared case file's inputs are ({@link SummaryCases}), then through the same content and writer
 * code as the export. A PDF equal to this one, text for text, states the dashboard's figures.
 */
final class PdfExpected {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private PdfExpected() {}

    /** Reads one API answer (status 200 checked by the caller). */
    @FunctionalInterface
    interface Api {
        JsonNode get(String pathAndQuery) throws Exception;
    }

    /**
     * A results department's figures as the API answers them.
     *
     * @param code the department code
     * @param period the period query, {@code range=30d} or {@code from=...&to=...}
     */
    static DashboardSummaries.Summary results(Api api, String code, String period) throws Exception {
        JsonNode dashboard = api.get("/api/v1/departments/" + code + "/dashboard?" + period);
        List<DashboardSummaries.Kpi> kpis = new ArrayList<>();
        for (JsonNode kpi : dashboard.get("kpis")) {
            ObjectNode input = JSON.createObjectNode();
            input.set("range", dashboard.get("range"));
            input.set("previousRange", dashboard.get("previousRange"));
            input.set("kpi", kpi);
            kpis.add(SummaryCases.kpi(input));
        }
        String volumeTitle = null;
        JsonNode trendChart = null;
        for (JsonNode chart : dashboard.get("charts")) {
            String metric = chart.get("metric").asString();
            String groupBy = SummaryCases.text(chart, "groupBy");
            if (volumeTitle == null
                    && metric.equals("results.volume")
                    && "day".equals(groupBy)
                    && chart.get("test").isNull()) {
                volumeTitle = chart.get("title").asString();
            }
        }
        for (String wanted : List.of("results.positivity_rate", "results.tat_median")) {
            for (JsonNode chart : dashboard.get("charts")) {
                if (trendChart == null
                        && chart.get("metric").asString().equals(wanted)
                        && "week".equals(SummaryCases.text(chart, "groupBy"))) {
                    trendChart = chart;
                }
            }
        }
        JsonNode daily = api.get("/api/v1/metrics/results.volume?department=" + code + "&groupBy=day&" + period);
        List<DashboardSummaries.Day> days = new ArrayList<>();
        for (JsonNode point : daily.get("series")) {
            days.add(new DashboardSummaries.Day(
                    LocalDate.parse(point.get("firstDay").asString()),
                    point.at("/value/count").asLong()));
        }
        DashboardSummaries.Volume volume =
                new DashboardSummaries.Volume(volumeTitle, SummaryCases.date(daily, "dataFrom"), days);

        DashboardSummaries.Trend trend = null;
        if (trendChart != null) {
            boolean positivity = trendChart.get("metric").asString().equals("results.positivity_rate");
            String test = SummaryCases.text(trendChart, "test");
            String testQuery = test == null ? "" : "&test=" + test;
            ObjectNode input = JSON.createObjectNode();
            input.put("kind", positivity ? "POSITIVITY" : "TURNAROUND");
            input.set("chart", trendChart);
            input.put("seriesName", positivity ? positivitySeriesName(dashboard, trendChart) : "Median");
            input.set(
                    "result",
                    api.get("/api/v1/metrics/" + trendChart.get("metric").asString() + "?department=" + code + testQuery
                            + "&groupBy=week&" + period));
            input.set(
                    "p90",
                    positivity
                            ? null
                            : api.get("/api/v1/metrics/results.tat_p90?department=" + code + testQuery
                                    + "&groupBy=week&" + period));
            trend = SummaryCases.trend(input);
        }
        return new DashboardSummaries.Summary(
                SummaryCases.range(dashboard.get("range")),
                SummaryCases.range(dashboard.get("previousRange")),
                kpis,
                volume,
                trend);
    }

    /** The dashboard's positivity series name: the label of the KPI with the chart's metric and test. */
    private static String positivitySeriesName(JsonNode dashboard, JsonNode chart) {
        for (JsonNode kpi : dashboard.get("kpis")) {
            if (kpi.get("metric").asString().equals(chart.get("metric").asString())
                    && kpi.get("test").equals(chart.get("test"))) {
                return kpi.get("label").asString();
            }
        }
        throw new AssertionError("a positivity chart without its KPI: the fixture needs another series name rule");
    }

    /**
     * Microbiology's figures as the API answers them.
     *
     * @param query the period query, with {@code &facility=} when one facility is chosen
     */
    static SummaryFixtures.Micro micro(Api api, String query) throws Exception {
        JsonNode dashboard = api.get("/api/v1/departments/micro/dashboard?" + query);
        List<AmrSummaries.Kpi> kpis = new ArrayList<>();
        for (JsonNode kpi : dashboard.get("kpis")) {
            ObjectNode input = JSON.createObjectNode();
            input.set("kpi", kpi);
            kpis.add(SummaryCases.amrKpi(input));
        }
        JsonNode monthly = api.get("/api/v1/metrics/amr.cultures?department=micro&groupBy=month&" + query);
        List<AmrSummaries.Month> months = new ArrayList<>();
        for (JsonNode point : monthly.get("series")) {
            months.add(new AmrSummaries.Month(
                    point.get("key").asString(),
                    LocalDate.parse(point.get("firstDay").asString()),
                    LocalDate.parse(point.get("lastDay").asString()),
                    point.at("/value/count").asLong()));
        }
        // S3b.13 U6c: the antibiogram of the same period and facility, as its endpoint answers it.
        AmrSummaries.Antibiogram antibiogram =
                SummaryCases.antibiogram(api.get("/api/v1/metrics/amr.antibiogram?department=micro&" + query));
        return new SummaryFixtures.Micro(new AmrSummaries.Summary(kpis), months, antibiogram);
    }

    /** The antibiotic reference list as {@code GET /api/v1/config/antibiotics} answers it, in its order. */
    static List<JsonNode> antibiotics(Api api) throws Exception {
        List<JsonNode> list = new ArrayList<>();
        api.get("/api/v1/config/antibiotics").get("antibiotics").forEach(list::add);
        return list;
    }

    /** The reference list's codes in its fixed order (the key's order). */
    static List<String> referenceCodes(Api api) throws Exception {
        return antibiotics(api).stream().map(row -> row.get("code").asString()).toList();
    }

    /** The reference list's names, read from the API (never from the document a scan reads). */
    static List<String> referenceNames(Api api) throws Exception {
        return antibiotics(api).stream().map(row -> row.get("name").asString()).toList();
    }

    /** The PDF the writer makes of {@code document}. */
    static byte[] pdf(SummaryPdfWriter writer, SummaryDocument document) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.write(document, out);
        return out.toByteArray();
    }

    /** When a summary says it was generated: its Info CreationDate (the heading's minute and the same day). */
    static Instant generatedAt(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return document.getDocumentInformation().getCreationDate().toInstant();
        }
    }
}
