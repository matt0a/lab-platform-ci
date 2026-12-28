package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewRun;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Scripted QC histories for the backfill tests (plan S2.3b): one run per day, level 2 measured five minutes after
 * level 1, every lot with SD 1 so a value is its lot's mean plus the planned z-score. The same {@link Plan} can be
 * written raw with plain SQL (what the seed does) or entered through the service, and the stored evaluations of the
 * two are compared by day and level, because their ids differ.
 */
final class QcHistoryFixture {

    static final Instant START = Instant.parse("2026-01-01T12:00:00Z");

    private static final long DAY_SECONDS = 86_400;
    private static final long LEVEL_GAP_SECONDS = 300;

    private final JdbcClient jdbc;
    private final UUID departmentId;
    private final UUID enteredBy;

    QcHistoryFixture(JdbcClient jdbc, UUID departmentId, UUID enteredBy) {
        this.jdbc = jdbc;
        this.departmentId = departmentId;
        this.enteredBy = enteredBy;
    }

    /** A control lot to create: used by {@code level} from {@code fromDay} on, target mean {@code mean}, SD 1. */
    record LotPlan(int level, int fromDay, int mean) {}

    record Lot(UUID id, int level, int fromDay, int mean) {}

    /** A test with its lots. */
    record History(QcTestKey key, List<Lot> lots) {

        UUID testId() {
            return key.testDefinitionId();
        }

        /** The lot {@code level} uses on {@code day}. */
        Lot lot(int level, int day) {
            return lots.stream()
                    .filter(lot -> lot.level() == level && lot.fromDay() <= day)
                    .max(Comparator.comparingInt(Lot::fromDay))
                    .orElseThrow();
        }

        BigDecimal value(Reading reading) {
            return BigDecimal.valueOf(lot(reading.level(), reading.day()).mean())
                    .add(reading.z());
        }
    }

    record Reading(int day, int level, BigDecimal z) {}

    /** The planned z-scores of a history, by day and level. */
    static final class Plan {

        private final TreeMap<Integer, BigDecimal> zScores = new TreeMap<>();

        /**
         * {@code days} days of both levels at -0.5 on even days and +0.5 on odd days: no rule fires, and no run of
         * same-side readings builds up.
         */
        static Plan alternating(int days) {
            Plan plan = new Plan();
            for (int day = 0; day < days; day++) {
                String z = day % 2 == 0 ? "-0.5" : "0.5";
                plan.set(day, 1, z).set(day, 2, z);
            }
            return plan;
        }

        Plan set(int day, int level, String z) {
            zScores.put(key(day, level), new BigDecimal(z));
            return this;
        }

        /** Sets {@code level} to {@code z} on the days {@code from} to {@code to}, both included. */
        Plan range(int from, int to, int level, String z) {
            for (int day = from; day <= to; day++) {
                set(day, level, z);
            }
            return this;
        }

        Plan without(int day, int level) {
            Plan copy = new Plan();
            copy.zScores.putAll(zScores);
            copy.zScores.remove(key(day, level));
            return copy;
        }

        Reading reading(int day, int level) {
            return new Reading(day, level, zScores.get(key(day, level)));
        }

        /** Every reading in time order. */
        List<Reading> readings() {
            return zScores.entrySet().stream()
                    .map(entry -> new Reading(entry.getKey() / 10, entry.getKey() % 10, entry.getValue()))
                    .toList();
        }

        private static int key(int day, int level) {
            return day * 10 + level;
        }
    }

    static Instant runAt(int day) {
        return START.plusSeconds(day * DAY_SECONDS);
    }

    static Instant measuredAt(int day, int level) {
        return runAt(day).plusSeconds((level - 1) * LEVEL_GAP_SECONDS);
    }

    /** A new test with the given lots. */
    History install(LotPlan... lots) {
        return install(UUID.randomUUID(), lots);
    }

    /** A new test with a chosen id (the backfill walks tests in id order) and the given lots. */
    History install(UUID testId, LotPlan... lots) {
        jdbc.sql("""
                        INSERT INTO test_definition (id, department_id, code, name, result_type, unit, display_decimals)
                        VALUES (:id, :department, :code, :name, 'NUMERIC', 'mmol/L', 1)
                        """)
                .param("id", testId)
                .param("department", departmentId)
                .param("code", "hist" + testId.toString().replace("-", ""))
                .param("name", "Synthetic history " + testId)
                .update();
        List<Lot> installed = new ArrayList<>();
        for (LotPlan lot : lots) {
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                                target_mean, target_sd, valid_from)
                            VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, 1, :validFrom)
                            """)
                    .param("id", id)
                    .param("department", departmentId)
                    .param("test", testId)
                    .param("level", lot.level())
                    .param("lotNo", "HIST-L" + lot.level() + "-" + id.toString().substring(0, 8))
                    .param("mean", BigDecimal.valueOf(lot.mean()))
                    .param("validFrom", utc(runAt(lot.fromDay()).minusSeconds(3600)))
                    .update();
            installed.add(new Lot(id, lot.level(), lot.fromDay(), lot.mean()));
        }
        return new History(new QcTestKey(departmentId, testId), List.copyOf(installed));
    }

    /** Two levels with one lot each: level 1 at mean 100, level 2 at mean 200. */
    History installTwoLevels() {
        return install(new LotPlan(1, 0, 100), new LotPlan(2, 0, 200));
    }

    /** Writes the plan as raw, unevaluated rows with plain SQL, as the synthetic seed does. */
    void insertRaw(History history, Plan plan) {
        Map<Integer, UUID> runs = new HashMap<>();
        for (Reading reading : plan.readings()) {
            UUID run = runs.computeIfAbsent(reading.day(), day -> insertRun(history, day));
            jdbc.sql("""
                            INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id,
                                                        qc_lot_id, value_numeric, measured_at, entered_by)
                            VALUES (:id, :department, :test, 'NUMERIC', :run, :lot, :value, :measuredAt, :enteredBy)
                            """)
                    .param("id", UUID.randomUUID())
                    .param("department", departmentId)
                    .param("test", history.testId())
                    .param("run", run)
                    .param("lot", history.lot(reading.level(), reading.day()).id())
                    .param("value", history.value(reading))
                    .param("measuredAt", utc(measuredAt(reading.day(), reading.level())))
                    .param("enteredBy", enteredBy)
                    .update();
        }
    }

    private UUID insertRun(History history, int day) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status)
                        VALUES (:id, :department, :test, :runAt, 'ACCEPTED')
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", history.testId())
                .param("runAt", utc(runAt(day)))
                .update();
        return id;
    }

    /** Enters the plan through the service one reading at a time, in time order; the caller holds a user scope. */
    void enterChronologically(QcEvaluationService service, History history, Plan plan) {
        Map<Integer, UUID> runs = new HashMap<>();
        for (Reading reading : plan.readings()) {
            UUID run = runs.get(reading.day());
            if (run == null) {
                NewRun newRun = new NewRun(
                        departmentId, history.testId(), runAt(reading.day()), List.of(newReading(history, reading)));
                runs.put(reading.day(), service.createRun(newRun).runId());
            } else {
                service.addReading(run, newReading(history, reading));
            }
        }
    }

    static NewReading newReading(History history, Reading reading) {
        return NewReading.numeric(
                history.lot(reading.level(), reading.day()).id(),
                history.value(reading),
                measuredAt(reading.day(), reading.level()));
    }

    /** The stored evaluation by place: {@code d11 L2 -> 2.5|1-2s,2-2s} and {@code run d11 -> REJECTED/OPEN}. */
    Map<String, String> evaluation(UUID testId) {
        TreeMap<String, String> evaluation = new TreeMap<>();
        jdbc.sql("""
                        SELECT floor((extract(epoch FROM m.measured_at) - :start) / 86400) AS day, l.level, m.z_score,
                               array_to_string(m.violations, ',') AS violations, m.evaluated_at IS NOT NULL AS evaluated
                          FROM qc_measurement m
                          JOIN qc_lot l ON l.id = m.qc_lot_id
                         WHERE m.test_definition_id = :test
                        """)
                .param("start", START.getEpochSecond())
                .param("test", testId)
                .query((rs, row) -> {
                    BigDecimal z = rs.getBigDecimal("z_score");
                    String text = (z == null ? "null" : z.stripTrailingZeros().toPlainString()) + "|"
                            + sorted(rs.getString("violations")) + "|" + rs.getBoolean("evaluated");
                    return Map.entry("d" + rs.getInt("day") + " L" + rs.getInt("level"), text);
                })
                .list()
                .forEach(entry -> evaluation.put(entry.getKey(), entry.getValue()));
        jdbc.sql("""
                        SELECT floor((extract(epoch FROM run_at) - :start) / 86400) AS day,
                               status || '/' || review_state AS state
                          FROM qc_run WHERE test_definition_id = :test
                        """)
                .param("start", START.getEpochSecond())
                .param("test", testId)
                .query((rs, row) -> Map.entry("run d" + rs.getInt("day"), rs.getString("state")))
                .list()
                .forEach(entry -> evaluation.put(entry.getKey(), entry.getValue()));
        return evaluation;
    }

    /** The reject rules stored per day (every rule except the 1-2s warning). */
    Map<Integer, Set<String>> rejectRulesByDay(UUID testId) {
        TreeMap<Integer, Set<String>> rules = new TreeMap<>();
        jdbc.sql("""
                        SELECT floor((extract(epoch FROM measured_at) - :start) / 86400) AS day, rule
                          FROM qc_measurement CROSS JOIN LATERAL unnest(violations) AS rule
                         WHERE test_definition_id = :test AND rule <> '1-2s'
                        """)
                .param("start", START.getEpochSecond())
                .param("test", testId)
                .query((rs, row) -> Map.entry(rs.getInt("day"), rs.getString("rule")))
                .list()
                .forEach(entry -> rules.computeIfAbsent(entry.getKey(), day -> new TreeSet<>())
                        .add(entry.getValue()));
        return rules;
    }

    /** Run id to day, for the test's runs. */
    Map<UUID, Integer> runDays(UUID testId) {
        return jdbc
                .sql("""
                        SELECT id, floor((extract(epoch FROM run_at) - :start) / 86400) AS day
                          FROM qc_run WHERE test_definition_id = :test
                        """)
                .param("start", START.getEpochSecond())
                .param("test", testId)
                .query((rs, row) -> Map.entry(rs.getObject("id", UUID.class), rs.getInt("day")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** Every evaluation, status, review and version of the test's readings and runs, as one comparable text. */
    String storedRows(UUID testId) {
        return jdbc.sql("""
                        SELECT coalesce((SELECT string_agg(concat_ws('|', id, z_score, violations, evaluated_at, version),
                                                           ';' ORDER BY id)
                                           FROM qc_measurement WHERE test_definition_id = :test), '')
                               || '#'
                               || coalesce((SELECT string_agg(concat_ws('|', id, status, review_state, review_changed_at,
                                                                        version), ';' ORDER BY id)
                                              FROM qc_run WHERE test_definition_id = :test), '')
                        """).param("test", testId).query(String.class).single();
    }

    private static String sorted(String violations) {
        return violations.isEmpty()
                ? ""
                : Arrays.stream(violations.split(",")).sorted().collect(Collectors.joining(","));
    }
}
