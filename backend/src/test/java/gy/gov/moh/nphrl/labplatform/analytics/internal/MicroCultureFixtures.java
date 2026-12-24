package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.accessionNo;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.at;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.patientCode;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Hand-checked Microbiology cultures written with plain SQL, as result entry stores them (S3b.4): a coded patient, a
 * Microbiology sample with its facility, the culture result and its isolates. Moved unchanged out of
 * {@link AmrDashboardIT} (plan S3b.10) so the dashboard tests, {@link HubIT} and {@link AmrHubSnapshotIT} share one
 * fixture and the hub's figures are checked against the same six cultures.
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
final class MicroCultureFixtures {

    static final UUID MICRO = SeededDepartments.MICRO_ID;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final UUID cultureTest;
    private final UUID enteredBy;

    /**
     * @param jdbc the test's database
     * @param cultureTest the id of Microbiology's culture test
     * @param enteredBy the id of the user recorded as having entered the cultures ({@code micro.entry})
     */
    MicroCultureFixtures(JdbcClient jdbc, UUID cultureTest, UUID enteredBy) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.cultureTest = Objects.requireNonNull(cultureTest, "cultureTest");
        this.enteredBy = Objects.requireNonNull(enteredBy, "enteredBy");
    }

    /**
     * One isolate: its organism, screen and phenotypes, and (S3b.13 U6c) its susceptibility letters, antibiotic code to
     * S, I or R in the order given (none by default), written as result entry stores them.
     */
    record Isolate(String organism, boolean screenComplete, List<String> phenotypes, Map<String, String> letters) {

        Isolate {
            letters = Collections.unmodifiableMap(new LinkedHashMap<>(letters));
        }

        /** An isolate without letters (every caller before S3b.13 U6c). */
        Isolate(String organism, boolean screenComplete, List<String> phenotypes) {
            this(organism, screenComplete, phenotypes, Map.of());
        }
    }

    /** What one stored culture is known by: the identifiers the privacy tests look for. */
    record StoredCulture(String patientCode, String accessionNo, UUID patientId, UUID resultId, UUID sampleId) {

        List<String> identifiers() {
            return List.of(patientCode, accessionNo, patientId.toString(), resultId.toString(), sampleId.toString());
        }
    }

    static Isolate kp(boolean screenComplete, String... phenotypes) {
        return new Isolate("KLEBSIELLA_PNEUMONIAE", screenComplete, List.of(phenotypes));
    }

    static Isolate ec(boolean screenComplete, String... phenotypes) {
        return new Isolate("ESCHERICHIA_COLI", screenComplete, List.of(phenotypes));
    }

    /**
     * The six cultures of the contract tests, on the window's first two days: blood at GPH (NO_GROWTH, CONTAMINATED,
     * ORGANISM_ISOLATED with CRE Klebsiella), blood at NARH (ORGANISM_ISOLATED with an unscreened Klebsiella; REJECTED)
     * and urine at NARH (ORGANISM_ISOLATED, E. coli with ESBL). Nationally: 6 cultures, blood positivity 2 of 4,
     * contamination 1 of 4; ESBL 1 of 2 screened Enterobacterales and CRE 1 of 2, each with 1 not screened; no
     * S. aureus.
     *
     * @return the stored cultures, in the order above
     */
    List<StoredCulture> fixture(LocalDate d0) {
        List<StoredCulture> stored = new ArrayList<>();
        stored.add(stored(at(d0, 9), "GPH", "BLOOD", "NO_GROWTH"));
        stored.add(stored(at(d0, 10), "GPH", "BLOOD", "CONTAMINATED"));
        stored.add(stored(at(d0, 11), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "CRE")));
        stored.add(stored(at(d0, 12), "NARH", "BLOOD", "ORGANISM_ISOLATED", kp(false)));
        stored.add(stored(at(d0.plusDays(1), 9), "NARH", "BLOOD", "REJECTED"));
        stored.add(stored(at(d0.plusDays(1), 10), "NARH", "URINE", "ORGANISM_ISOLATED", ec(true, "ESBL")));
        return List.copyOf(stored);
    }

    /** One culture of a new coded patient with a new accession number; returns what it is known by. */
    StoredCulture stored(Instant receivedAt, String facility, String specimen, String category, Isolate... isolates) {
        String patientCode = patientCode();
        String accession = accessionNo();
        UUID patient = patient(patientCode);
        UUID result = culture(accession, receivedAt, patient, facility, specimen, category, isolates);
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        return new StoredCulture(patientCode, accession, patient, result, sample);
    }

    UUID patient(String code) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, 'F', '25-34', 4, now())
                        """).param("id", id).param("code", code).update();
        return id;
    }

    /** A Microbiology sample and its culture result with its isolates, as result entry stores them (S3b.4). */
    UUID culture(
            String accession,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String category,
            Isolate... isolates) {
        UUID test = cultureTest;
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        UUID facilityId = jdbc.sql("SELECT id FROM facility WHERE code = :code")
                .param("code", facility)
                .query(UUID.class)
                .single();
        UUID sample = UUID.randomUUID();
        UUID result = UUID.randomUUID();
        OffsetDateTime received = receivedAt.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at, facility_id)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now(), :facility)
                        """)
                .param("id", sample)
                .param("accession", accession)
                .param("patient", patient)
                .param("department", MICRO)
                .param("receivedAt", received)
                .param("facility", facilityId)
                .update();
        ObjectNode attributes = JSON.createObjectNode();
        attributes.put("specimen", specimen);
        attributes.put("category", category);
        if (isolates.length > 0) {
            ArrayNode entries = attributes.putArray("isolates");
            for (Isolate isolate : isolates) {
                ObjectNode entry = entries.addObject();
                entry.put("organism", isolate.organism());
                entry.put("screen_complete", isolate.screenComplete());
                if (isolate.screenComplete()) {
                    ArrayNode phenotypes = entry.putArray("phenotypes");
                    isolate.phenotypes().forEach(phenotypes::add);
                }
                if (!isolate.letters().isEmpty()) {
                    ObjectNode letters = entry.putObject("susceptibility");
                    isolate.letters().forEach(letters::put);
                }
            }
        }
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :category,
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", result)
                .param("sample", sample)
                .param("department", MICRO)
                .param("test", test)
                .param("schema", schema)
                .param("receivedAt", received)
                .param("category", category)
                .param("attributes", JSON.writeValueAsString(attributes))
                .param("enteredBy", enteredBy)
                .update();
        for (int i = 0; i < isolates.length; i++) {
            UUID isolateId = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                        screen_complete, phenotypes)
                            VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, :screen,
                                    CAST(:phenotypes AS text[]))
                            """)
                    .param("id", isolateId)
                    .param("result", result)
                    .param("department", MICRO)
                    .param("position", i + 1)
                    .param("organism", isolates[i].organism())
                    .param("screen", isolates[i].screenComplete())
                    .param("phenotypes", isolates[i].phenotypes().toArray(String[]::new))
                    .update();
            for (Map.Entry<String, String> letter : isolates[i].letters().entrySet()) {
                jdbc.sql("""
                                INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id,
                                                                           antibiotic_code, interpretation)
                                VALUES (:id, :isolate, :department, :code, :letter)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("isolate", isolateId)
                        .param("department", MICRO)
                        .param("code", letter.getKey())
                        .param("letter", letter.getValue())
                        .update();
            }
        }
        return result;
    }
}
