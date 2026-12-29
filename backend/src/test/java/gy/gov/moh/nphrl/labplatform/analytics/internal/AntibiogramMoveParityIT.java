package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.COUNTED_VIEW;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.FIRST_ISOLATES;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.FROM;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.LETTERS_ON_FIRST_ISOLATES;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.MICRO;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.LetterMoveMigrationSupport.TO;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The antibiogram gives the same answer after step M7.5 as before it (main-application plan, stage 7, step M7.5; 5f
 * (f): stage 7 changes no figure). On {@link LetterMoveMigrationSupport}'s data, migrated to migration A4's version by
 * description, where both the old letters table ({@code result_isolate_susceptibility}) and the counted view
 * ({@code ast_counted_result}) exist: the antibiogram statement as it was before this step ({@link
 * AmrSqlTest#ANTIBIOGRAM_AT_M7_0A}, over the old table) and the statement of today ({@link AmrSql#ANTIBIOGRAM}, over
 * the view) return the same rows when each is wrapped in the same fixed {@code ORDER BY} (Erratum 1 to 5f, Y27): neither
 * statement has a final {@code ORDER BY} (the only one in the text ranks the first isolates inside a window), so
 * comparing their unwrapped order would test the planner, not the move. Both run with the same parameters.
 *
 * <p>Before the comparison, the data's expected counts are asserted on the old statement (10 first isolates, 16 of
 * their letters; worked out in {@link LetterMoveMigrationSupport}), so the parity is never shown on an empty answer.
 * The cases hold what the comparison must survive: the first-isolate rule leaving out a later culture of the same
 * patient and organism, a rejected culture with letters, an {@code OTHER} specimen, non-synthetic rows, two form
 * versions, isolates without letters (counted in the totals only) and an isolate written by M7.3's writer.
 *
 * <p>It runs at A4's version by name, whatever number A4 gets at the merge; a later plan that changes the
 * antibiogram's fragment retires it as a named change (5f, "New tests of this plan that name something a later step
 * removes"). On the seeded database the proof is the existing pinned answers ({@code AmrAntibiogramIT},
 * {@code PdfSummaryIT}, the demo story), unchanged.
 */
class AntibiogramMoveParityIT {

    /** The facility parameter when no facility is filtered, as {@code AmrMetricsJdbc} binds it. */
    private static final UUID NO_FILTER = new UUID(0, 0);

    /** One antibiogram row as text, with a fixed order over both grouping sets. */
    private static final String ROWS = """
            SELECT q.form_schema_id || '|' || q.organism_code || '|' || q.specimen || '|'
                   || coalesce(q.antibiotic_code, '-') || '|' || q.isolate_total || '|' || q.first_isolates || '|'
                   || q.susceptible || '|' || q.intermediate || '|' || q.resistant
              FROM (%s) q
             ORDER BY q.form_schema_id, q.organism_code, q.specimen, q.isolate_total DESC, q.antibiotic_code
            """;

    /** The first isolates (the total rows) and the letters counted (the antibiotic rows). */
    private static final String SUMS = """
            SELECT coalesce(sum(q.first_isolates) FILTER (WHERE q.isolate_total = 1), 0) AS first_isolates,
                   coalesce(sum(q.susceptible + q.intermediate + q.resistant) FILTER (WHERE q.isolate_total = 0), 0)
                       AS letters
              FROM (%s) q
            """;

    @Test
    void theAntibiogramOverTheCountedViewEqualsTheAntibiogramOverTheOldTable() {
        assertThat(AmrSql.ANTIBIOGRAM)
                .as("the statement of today is not the copy of before the step")
                .isNotEqualTo(AmrSqlTest.ANTIBIOGRAM_AT_M7_0A);
        try (LetterMoveMigrationSupport support = LetterMoveMigrationSupport.beforeTheCopy()) {
            support.migrateTo(COUNTED_VIEW);
            JdbcClient jdbc = support.jdbc();
            assertThat(jdbc.sql("SELECT to_regclass('public.ast_counted_result') IS NOT NULL")
                            .query(Boolean.class)
                            .single())
                    .as("the view exists at A4's version")
                    .isTrue();
            UUID cultureTest = support.cultureTest();

            Map<String, Object> before = sums(jdbc, AmrSqlTest.ANTIBIOGRAM_AT_M7_0A, cultureTest);
            assertThat(((Number) before.get("first_isolates")).longValue()).isEqualTo(FIRST_ISOLATES);
            assertThat(((Number) before.get("letters")).longValue()).isEqualTo(LETTERS_ON_FIRST_ISOLATES);

            List<String> overTheOldTable = rows(jdbc, AmrSqlTest.ANTIBIOGRAM_AT_M7_0A, cultureTest);
            List<String> overTheView = rows(jdbc, AmrSql.ANTIBIOGRAM, cultureTest);

            assertThat(overTheOldTable).isNotEmpty();
            assertThat(overTheView).isEqualTo(overTheOldTable);
        }
    }

    private static List<String> rows(JdbcClient jdbc, String statement, UUID cultureTest) {
        return bind(jdbc.sql(ROWS.formatted(statement)), cultureTest)
                .query(String.class)
                .list();
    }

    private static Map<String, Object> sums(JdbcClient jdbc, String statement, UUID cultureTest) {
        return bind(jdbc.sql(SUMS.formatted(statement)), cultureTest).query().singleRow();
    }

    /** The parameters {@code AmrMetricsJdbc.antibiogram} binds, for Microbiology, every facility, the window. */
    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, UUID cultureTest) {
        return spec.param("department", MICRO)
                .param("allowed", new UUID[] {MICRO})
                .param("tests", new UUID[] {cultureTest})
                .param("from", FROM.atOffset(ZoneOffset.UTC))
                .param("to", TO.atOffset(ZoneOffset.UTC))
                .param("allFacilities", true)
                .param("facility", NO_FILTER);
    }
}
