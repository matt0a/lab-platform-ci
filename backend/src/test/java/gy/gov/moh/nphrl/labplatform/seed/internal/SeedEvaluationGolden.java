package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcEvaluator;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcLotTargets;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.ReadingEvaluation;
import gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.RunEvaluation;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The reviewed record of the seed's complete QC evaluation (plan S2.3b): {@code qc/seed-evaluation.golden.json} lists
 * every violation of the seed by test, lot, level and day, including the incidental 1-2s warnings that normal noise
 * produces, and each test's run statuses.
 *
 * <p><b>Changing the seed or the rules</b> means regenerating the file and reviewing its diff by hand:
 * {@code ./mvnw -B test -Dtest=QcSeedGoldenFileTest -Dqc.golden.update=true}, from {@code backend/}.
 */
final class SeedEvaluationGolden {

    static final Path FILE = Path.of("src/test/resources/qc/seed-evaluation.golden.json");

    static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");

    static final String UPDATE_PROPERTY = "qc.golden.update";

    private static final Comparator<Finding> ORDER = Comparator.comparing(Finding::test)
            .thenComparingInt(Finding::day)
            .thenComparing(Finding::level, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Finding::control, Comparator.nullsLast(Comparator.naturalOrder()));

    private SeedEvaluationGolden() {}

    /**
     * Every rule one reading broke.
     *
     * @param level the control level; null for a kit control; set for a limit control (S3.13 U4a4b)
     * @param control the control's name: a kit control's, or a limit control's (which carries both); null for a
     *     numeric level
     * @param day seed day number (0 = first day, 179 = anchor)
     * @param rules rule codes in the engine's order
     */
    record Finding(String test, String lot, Integer level, String control, int day, List<String> rules) {

        Finding {
            rules = List.copyOf(rules);
        }

        boolean rejects() {
            return rules.stream().anyMatch(rule -> !rule.equals(QcViolation.RULE_1_2S.code()));
        }
    }

    /** How many of a test's runs ended with each status. */
    record RunCounts(long accepted, long warning, long rejected) {}

    /** The complete evaluation of the seed. */
    record Evaluation(List<Finding> findings, Map<String, RunCounts> runs) {

        Evaluation {
            findings = findings.stream().sorted(ORDER).toList();
            runs = new TreeMap<>(runs);
        }
    }

    /** The S2.2 engine's evaluation of the generated seed, one test's complete history at a time. */
    static Evaluation ofGeneratedSeed() {
        QcSeedData data = new QcSeedGenerator().generate(RealQcConfig.load(), SeedContext.of(ANCHOR));
        Map<UUID, Lot> lots = data.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));
        Map<UUID, List<Measurement>> byTest = new LinkedHashMap<>();
        data.measurements()
                .forEach(m -> byTest.computeIfAbsent(m.testDefinitionId(), test -> new ArrayList<>())
                        .add(m));

        List<Finding> findings = new ArrayList<>();
        Map<String, RunCounts> runs = new TreeMap<>();
        byTest.forEach((test, measurements) -> {
            QcStreamEvaluation evaluation = QcEvaluator.evaluateStream(measurements.stream()
                    .map(m -> reading(m, lots.get(m.lotId())))
                    .toList());
            for (Measurement m : measurements) {
                ReadingEvaluation reading = evaluation.reading(m.id());
                if (!reading.violations().isEmpty()) {
                    Lot lot = lots.get(m.lotId());
                    findings.add(new Finding(
                            lot.testCode(),
                            lot.lotNo(),
                            lot.level(),
                            lot.controlName(),
                            m.day(),
                            reading.violations().stream().map(QcViolation::code).toList()));
                }
            }
            String code = lots.get(measurements.getFirst().lotId()).testCode();
            runs.put(code, counts(evaluation.runs()));
        });
        return new Evaluation(findings, runs);
    }

    private static RunCounts counts(List<RunEvaluation> runs) {
        return new RunCounts(
                count(runs, QcRunStatus.ACCEPTED), count(runs, QcRunStatus.WARNING), count(runs, QcRunStatus.REJECTED));
    }

    private static long count(List<RunEvaluation> runs, QcRunStatus status) {
        return runs.stream().filter(run -> run.status() == status).count();
    }

    /** One branch per control type (S3.13 U4a4b); any other type throws. */
    private static QcReading reading(Measurement m, Lot lot) {
        return switch (lot.controlType()) {
            case QcSeedData.NUMERIC -> {
                QcLotTargets targets = QcLotTargets.numeric(lot.id(), lot.level(), lot.targetMean(), lot.targetSd());
                yield QcReading.numeric(m.id(), m.runId(), targets, m.measuredAt(), m.valueNumeric());
            }
            case QcSeedData.CATEGORICAL -> {
                QcLotTargets targets = QcLotTargets.categorical(lot.id(), lot.expectedValue());
                yield QcReading.categorical(m.id(), m.runId(), targets, m.measuredAt(), m.valueText());
            }
            case QcSeedData.LIMIT -> {
                QcLotTargets targets =
                        QcLotTargets.limit(lot.id(), lot.level(), LimitSide.valueOf(lot.limitSide()), lot.limitValue());
                yield QcReading.limit(m.id(), m.runId(), targets, m.measuredAt(), m.valueNumeric());
            }
            default -> throw new IllegalArgumentException("unknown control type " + lot.controlType());
        };
    }

    /** The file's text for {@code evaluation}: one line per run summary and per finding, so diffs are readable. */
    static String render(Evaluation evaluation) {
        SeedContext context = SeedContext.of(ANCHOR);
        StringBuilder json = new StringBuilder("{\n");
        json.append("  \"seed\": ").append(SeedContext.SEED).append(",\n");
        json.append("  \"anchor\": \"").append(ANCHOR).append("\",\n");
        json.append("  \"days\": ").append(SeedContext.DAYS).append(",\n");
        json.append("  \"runStatuses\": [\n");
        json.append(evaluation.runs().entrySet().stream()
                .map(entry -> "    {\"test\": \"%s\", \"accepted\": %d, \"warning\": %d, \"rejected\": %d}"
                        .formatted(
                                entry.getKey(),
                                entry.getValue().accepted(),
                                entry.getValue().warning(),
                                entry.getValue().rejected()))
                .collect(Collectors.joining(",\n")));
        json.append("\n  ],\n  \"violations\": [\n");
        json.append(evaluation.findings().stream()
                .map(finding ->
                        "    {\"test\": \"%s\", \"lot\": \"%s\", \"level\": %s, \"control\": %s, \"day\": %d, \"date\": \"%s\", \"rules\": [%s]}"
                                .formatted(
                                        finding.test(),
                                        finding.lot(),
                                        finding.level(),
                                        finding.control() == null ? "null" : "\"" + finding.control() + "\"",
                                        finding.day(),
                                        context.date(finding.day()),
                                        finding.rules().stream()
                                                .map(rule -> "\"" + rule + "\"")
                                                .collect(Collectors.joining(", "))))
                .collect(Collectors.joining(",\n")));
        json.append("\n  ]\n}\n");
        return json.toString();
    }

    /** The reviewed file's text, with line endings normalised. */
    static String readFile() {
        try {
            return Files.readString(FILE, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void writeFile(String text) {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
