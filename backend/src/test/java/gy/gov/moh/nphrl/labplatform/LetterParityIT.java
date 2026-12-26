package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Both tables written alike (main-application plan, stage 7, step M7.3, design choice (d)): while the old letters table
 * and the new susceptibility tables both exist, every writer writes both, with the same row ids. On a container of its
 * own (its properties give it its own context; {@code TestcontainersConfiguration} declares the container as a bean of
 * the context), so rows other tests left on the shared database never enter the comparison: the synthetic seed runs at
 * start-up (the golden anchor), then a set of cultures is saved through the API, and three things are compared: the old
 * table, {@code ast_result}, and the source of every letter (the cultures' saved attributes, which hold exactly the
 * letters the generator drew for the seed, and the letters sent for the API saves). Every isolate with letters has
 * exactly one {@code FORM_LETTERS} test, every other isolate none, and every test points at Microbiology's CLSI form
 * statement. Step M7.7 removes the old-table third; the comparison with the source stays. All data is synthetic.
 */
@TestPropertySource(
        properties = {
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + LetterParityIT.ANCHOR,
            "labplatform.qc.backfill.enabled=false"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LetterParityIT extends SamplesAndResultsApiSupport {

    /** The golden anchor of the seed's own pins ({@code SyntheticSeedIT.ANCHOR}). */
    static final String ANCHOR = "2026-11-16";

    /**
     * The seed's own pin of its letters at the golden anchor ({@code MicroSeedIT.PINNED_LETTERS_MD5}, over the same
     * text: {@link #LETTERS_CHECKSUM_SQL}); a reviewed change there is a reviewed change here.
     */
    private static final String PINNED_LETTERS_MD5 = "72024ca8a857fd2c2347dc7eff06a026";

    /** As {@code MicroSeedIT.LETTERS_CHECKSUM_SQL}: the Microbiology letters of the old table as text, in id order. */
    private static final String LETTERS_CHECKSUM_SQL = """
            SELECT md5(string_agg(concat_ws('|', id, isolate_id, department_id, antibiotic_code, interpretation,
                                            is_synthetic), ';' ORDER BY id))
              FROM result_isolate_susceptibility WHERE department_id = '01900000-0000-7000-8000-000000000103'
            """;

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    private static final String MICRO_ENTRY = "micro.entry";

    /** The letters the API saves send: three cultures, one of them with three isolates that all carry letters. */
    private static final int SAVED_LETTERS = 9;

    private long seededLetters;

    private final List<UUID> savedCultures = new ArrayList<>();

    @BeforeAll
    void seedThenSaveCultures() throws Exception {
        seededLetters = count("SELECT count(*) FROM result_isolate_susceptibility WHERE department_id = :micro");
        assertThat(seededLetters).as("the seed wrote letters").isGreaterThan(5000);
        assertThat(jdbc.sql(LETTERS_CHECKSUM_SQL).query(String.class).single())
                .as("the seed's letters are its pinned letters")
                .isEqualTo(PINNED_LETTERS_MD5);

        save(culture(
                "BLOOD",
                letters(isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE", "ESBL")), "IPM", "R", "CIP", "S"),
                letters(isolate("ESCHERICHIA_COLI", true, List.of()), "CIP", "I", "GEN", "S"),
                letters(isolate("ACINETOBACTER_BAUMANNII", true, List.of("MBL")), "IPM", "R")));
        save(culture(
                "URINE",
                letters(isolate("ESCHERICHIA_COLI", true, List.of("ESBL")), "AMP", "R", "NIT", "S"),
                isolate("STAPHYLOCOCCUS_AUREUS", false, null)));
        save(culture("BLOOD", letters(isolate("PSEUDOMONAS_AERUGINOSA", true, List.of()), "CAZ", "S", "CIP", "R")));
        assertThat(count("""
                        SELECT count(*) FROM result_isolate_susceptibility t JOIN result_isolate i ON i.id = t.isolate_id
                         WHERE i.result_id = ANY(:saved)
                        """)).as("the letters the API saves wrote").isEqualTo(SAVED_LETTERS);
    }

    @Test
    void theOldTableAndAstResultHoldTheSameRows() {
        String old = """
                SELECT md5(coalesce(string_agg(concat_ws('|', id, isolate_id, department_id, antibiotic_code,
                                                         interpretation, is_synthetic), ';' ORDER BY id), ''))
                  FROM result_isolate_susceptibility
                """;
        String moved = """
                SELECT md5(coalesce(string_agg(concat_ws('|', r.id, t.isolate_id, r.department_id, r.antibiotic_code,
                                                         r.category, r.is_synthetic), ';' ORDER BY r.id), ''))
                  FROM ast_result r JOIN ast_test t ON t.id = r.ast_test_id
                """;

        assertThat(count("SELECT count(*) FROM ast_result"))
                .isEqualTo(count("SELECT count(*) FROM result_isolate_susceptibility"))
                .isEqualTo(seededLetters + SAVED_LETTERS);
        assertThat(firstDifference())
                .as("the first old row without an equal ast_result row (id only)")
                .isNull();
        assertThat(jdbc.sql(moved).query(String.class).single())
                .isEqualTo(jdbc.sql(old).query(String.class).single());
        assertThat(count("""
                        SELECT count(*) FROM ast_result
                         WHERE outcome <> 'TESTED' OR method <> 'NOT_RECORDED' OR reported <> 'REPORTED'
                            OR mic_value IS NOT NULL OR mic_sign IS NOT NULL OR mic_unit IS NOT NULL
                            OR zone_mm IS NOT NULL
                        """))
                .as("every letter is TESTED, NOT_RECORDED, REPORTED, with no measured value")
                .isZero();
    }

    @Test
    void eachTableAgreesWithTheLettersOfTheSavedAttributes() {
        // The source of every letter: each culture's attributes, isolates[n].susceptibility, isolate n + 1.
        String source = """
                SELECT md5(coalesce(string_agg(x.line, ';' ORDER BY x.line), ''))
                  FROM (SELECT concat_ws('|', i.id, letter.key, letter.value #>> '{}', r.is_synthetic) AS line
                          FROM result r
                          JOIN result_isolate i ON i.result_id = r.id
                          CROSS JOIN LATERAL jsonb_each(r.attributes -> 'isolates' -> (i.position - 1) -> 'susceptibility')
                               AS letter
                         WHERE r.department_id = :micro) x
                """;
        String old = """
                SELECT md5(coalesce(string_agg(x.line, ';' ORDER BY x.line), ''))
                  FROM (SELECT concat_ws('|', isolate_id, antibiotic_code, interpretation, is_synthetic) AS line
                          FROM result_isolate_susceptibility WHERE department_id = :micro) x
                """;
        String moved = """
                SELECT md5(coalesce(string_agg(x.line, ';' ORDER BY x.line), ''))
                  FROM (SELECT concat_ws('|', t.isolate_id, r.antibiotic_code, r.category, r.is_synthetic) AS line
                          FROM ast_result r JOIN ast_test t ON t.id = r.ast_test_id
                         WHERE r.department_id = :micro) x
                """;
        long sourceLetters = count("""
                SELECT count(*) FROM result r
                  JOIN result_isolate i ON i.result_id = r.id
                 CROSS JOIN LATERAL jsonb_each(r.attributes -> 'isolates' -> (i.position - 1) -> 'susceptibility')
                 WHERE r.department_id = :micro
                """);

        assertThat(sourceLetters).isEqualTo(seededLetters + SAVED_LETTERS);
        String expected = text(source);
        assertThat(text(old)).as("the old table against the attributes").isEqualTo(expected);
        assertThat(text(moved)).as("ast_result against the attributes").isEqualTo(expected);
    }

    @Test
    void everyIsolateWithLettersHasExactlyOneLettersTestAndEveryOtherNone() {
        assertThat(count("""
                        SELECT count(*) FROM result_isolate i
                         WHERE EXISTS (SELECT 1 FROM result_isolate_susceptibility t WHERE t.isolate_id = i.id)
                           AND (SELECT count(*) FROM ast_test a
                                 WHERE a.isolate_id = i.id AND a.source = 'FORM_LETTERS') <> 1
                        """))
                .as("isolates with letters without exactly one letters test")
                .isZero();
        assertThat(count("""
                        SELECT count(*) FROM ast_test a
                         WHERE NOT EXISTS (SELECT 1 FROM result_isolate_susceptibility t WHERE t.isolate_id = a.isolate_id)
                        """)).as("tests of isolates without letters").isZero();
        assertThat(count("SELECT count(*) FROM ast_test WHERE source <> 'FORM_LETTERS' OR card_code IS NOT NULL"))
                .isZero();
        assertThat(count("SELECT count(DISTINCT isolate_id) FROM result_isolate_susceptibility"))
                .as("not vacuous: there are isolates with letters, and isolates without")
                .isEqualTo(count("SELECT count(*) FROM ast_test"))
                .isLessThan(count("SELECT count(*) FROM result_isolate"));
    }

    @Test
    void everyTestPointsAtTheClsiFormStatementWithItsResultsEntryAndItsIsolatesFlag() {
        assertThat(jdbc.sql("""
                                SELECT DISTINCT s.department_id || '|' || s.standard || '|' || s.guideline_text || '|'
                                       || s.origin || '|' || (s.parameter_set_name IS NULL)
                                       || (s.parameter_set_modified_on IS NULL) || (s.software_version IS NULL)
                                  FROM ast_test a JOIN interpretation_setting s ON s.id = a.interpretation_setting_id
                                """).query(String.class).list())
                .containsExactly(MICRO + "|CLSI|CLSI M100, 36th edition|FORM_STATEMENT|truetruetrue");
        assertThat(count("""
                        SELECT count(*) FROM ast_test a
                          JOIN result_isolate i ON i.id = a.isolate_id JOIN result r ON r.id = i.result_id
                         WHERE a.recorded_at <> r.entered_at OR a.recorded_by <> r.entered_by
                            OR a.is_synthetic <> i.is_synthetic OR a.department_id <> i.department_id
                        """))
                .as("tests whose entry, flag or department is not their culture's and isolate's")
                .isZero();
        assertThat(count("""
                        SELECT count(*) FROM ast_test a
                          JOIN result_isolate i ON i.id = a.isolate_id
                         WHERE i.result_id = ANY(:saved)
                        """))
                .as("the API saves' tests: five isolates with letters (3 + 1 + 1)")
                .isEqualTo(5);
    }

    // ---- helpers ----

    private void save(Map<String, Object> attributes) throws Exception {
        MvcResult saved = postAs(MICRO_ENTRY, RESULTS, cultureBody(microAccession(MICRO_ENTRY), attributes));
        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode body = jsonMapper.readTree(saved.getResponse().getContentAsString());
        savedCultures.add(UUID.fromString(body.get("id").asString()));
    }

    private static Map<String, Object> letters(Map<String, Object> isolate, String... codesAndLetters) {
        Map<String, Object> letters = new LinkedHashMap<>();
        for (int i = 0; i < codesAndLetters.length; i += 2) {
            letters.put(codesAndLetters[i], codesAndLetters[i + 1]);
        }
        isolate.put("susceptibility", letters);
        return isolate;
    }

    private long count(String sql) {
        return jdbc.sql(sql)
                .params(Map.of("micro", MICRO, "saved", savedCultures.toArray(UUID[]::new)))
                .query(Long.class)
                .single();
    }

    private String text(String sql) {
        return jdbc.sql(sql).param("micro", MICRO).query(String.class).single();
    }

    /** The id of the first old row (in id order) that has no equal {@code ast_result} row; null when none. */
    private UUID firstDifference() {
        return jdbc.sql("""
                        SELECT o.id FROM result_isolate_susceptibility o
                         WHERE NOT EXISTS (SELECT 1 FROM ast_result r JOIN ast_test t ON t.id = r.ast_test_id
                                            WHERE r.id = o.id AND t.isolate_id = o.isolate_id
                                              AND r.department_id = o.department_id
                                              AND r.antibiotic_code = o.antibiotic_code
                                              AND r.category = o.interpretation AND r.is_synthetic = o.is_synthetic)
                         ORDER BY o.id LIMIT 1
                        """).query(UUID.class).optional().orElse(null);
    }
}
