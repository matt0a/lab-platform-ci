package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportLoadLookup.FoundLoad;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The loads through the real endpoints (main-application plan 5c, steps S5.10d and S5.10l, with E24, E61, E64, E88, E99,
 * E105 and E138), in the shared isolation context ({@code ci}) on PostgreSQL 17.
 *
 * <p><b>The list (S5.10d).</b>
 *
 * <ul>
 *   <li>Data entry, the Senior scientist and the Lab head of the department see every load of it, newest first, with {@code uploadedByYou} for
 *       their own only; no other person's identifier, no accession number, never the file's fingerprint.
 *   <li>The Director, the Admin and a Viewer, who see the department without an import permission there: 403. A
 *       department the caller cannot see and a code that names none: the unknown department's one 404. Microbiology's own
 *       Data entry login, whose department no profile names: its loads, none today (E99).
 *   <li>Keyset paging: every load once, newest first, loads of the same instant in one order.
 * </ul>
 *
 * <p><b>One load (S5.10l).</b> Shown to every holder of an import permission in its department; to everyone else, and on
 * every branch of its state and its creator, the unknown id's 404, body for body.
 *
 * <p><b>The lookup's value (S5.10u).</b> It is made for a person only, and answers only in the very access context it was
 * made in.
 *
 * <p>The sealed department's cases are {@code ImportSealedDepartmentIT}'s, the closed gate's
 * {@code ImportGateNoSyntheticProfileIT}'s, and the non-default body limit's {@code ImportUploadOneSlotIT}'s: each needs
 * a context of its own.
 *
 * <p>The shared database may hold loads other classes keep (those a manifest row refers to), so a case looks for its own
 * loads and never counts the department's. Synthetic data only.
 */
class ImportLoadsIT extends DepartmentIsolationIT {

    static final String LOADS = "/api/v1/imports";

    /** Microbiology's Data entry login (the dev user seeder's, in the {@code ci} profile). */
    static final String MICRO_ENTRY = "micro.entry";

    /** A Viewer of Haematology/Chemistry and nothing else. */
    static final String HAEM_CHEM_VIEWER = "imports.haemchem.viewer";

    /** A Senior scientist of Haematology/Chemistry: both import permissions there (S5.3a). */
    static final String HAEM_CHEM_SENIOR = "imports.haemchem.senior";

    /** A holder of the quality assurance role: a laboratory-wide grant that covers no department. */
    static final String QUALITY_ASSURANCE = "imports.quality.assurance";

    /** E88's account: a Viewer of Haematology/Chemistry who holds {@code IMPORT_LOAD} in Serology. */
    static final String VIEWER_HERE_ENTRY_ELSEWHERE = "imports.haemchem.viewer.serology.entry";

    @Autowired
    PasswordEncoder passwordEncoder;

    /** The uploads counted per person (S5.10t): forgotten before each case, never the slots' holds or permits. */
    @Autowired
    UploadCounts uploadCounts;

    @Autowired
    ImportLoadLookup lookup;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void samplesAndLogins() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        uploadCounts.forgetAll();
        UploadFixtures.registerCorpusSamples(jdbc);
        String hash = passwordEncoder.encode(SEED_PASSWORD);
        UploadFixtures.login(jdbc, HAEM_CHEM_VIEWER, hash, Map.of(HAEM_CHEM, "VIEWER"));
        UploadFixtures.login(jdbc, HAEM_CHEM_SENIOR, hash, Map.of(HAEM_CHEM, "SENIOR_SCIENTIST"));
        UploadFixtures.login(jdbc, QUALITY_ASSURANCE, hash, Collections.singletonMap(null, "QUALITY_ASSURANCE"));
        UploadFixtures.login(
                jdbc, VIEWER_HERE_ENTRY_ELSEWHERE, hash, Map.of(HAEM_CHEM, "VIEWER", SEROLOGY, "DATA_ENTRY"));
        identityLookup.evictAll();
    }

    @AfterEach
    void removeLoads() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
    }

    // ==== S5.10d: the list ====

    @Test
    void theDepartmentsLoadsAreListedNewestFirstWithTheCallersOwnMarked() throws Exception {
        CorpusFile entrysFile = SyntheticFiles.template("glucose");
        CorpusFile headsFile = UploadFixtures.file("variant/glucose-overlapping.csv");
        UUID entrys = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", entrysFile);
        UUID heads = upload(HAEM_CHEM_HEAD, "haem-chem", "glucose", headsFile);

        JsonNode toTheEntry = listed(HAEM_CHEM_ENTRY, "haem-chem");
        JsonNode toTheHead = listed(HAEM_CHEM_HEAD, "haem-chem");

        assertThat(toTheEntry.at("/items/0/id").asString()).as("newest first").isEqualTo(heads.toString());
        assertThat(toTheEntry.at("/items/1/id").asString()).isEqualTo(entrys.toString());
        assertThat(toTheEntry.at("/items/0/uploadedByYou").asBoolean())
                .as("the Lab head's load, to Data entry")
                .isFalse();
        assertThat(toTheEntry.at("/items/1/uploadedByYou").asBoolean()).isTrue();
        assertThat(toTheHead.at("/items/0/uploadedByYou").asBoolean()).isTrue();
        assertThat(toTheHead.at("/items/1/uploadedByYou").asBoolean()).isFalse();
        JsonNode toTheSenior = listed(HAEM_CHEM_SENIOR, "haem-chem");
        assertThat(toTheSenior.at("/items/0/id").asString()).isEqualTo(heads.toString());
        assertThat(toTheSenior.at("/items/0/uploadedByYou").asBoolean())
                .as("neither load is the Senior scientist's")
                .isFalse();
        assertThat(toTheSenior.at("/items/1/uploadedByYou").asBoolean()).isFalse();
        JsonNode load = toTheEntry.at("/items/1");
        assertThat(load.get("department").asString()).isEqualTo("haem-chem");
        assertThat(load.get("test").asString()).isEqualTo("glucose");
        assertThat(load.get("status").asString()).isEqualTo("STAGED");
        assertThat(load.get("outcomeCode").isNull()).isTrue();
        assertThat(load.get("newRows").asInt()).isEqualTo(5);
        assertThat(load.get("version").asInt()).isZero();
        assertThat(load.get("finishedAt").isNull()).isTrue();
        assertThat(toTheEntry.get("uploadLimitBytes").asInt())
                .as("E24: the body limit in force, here the default")
                .isEqualTo(Integer.parseInt(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES));

        String body = toTheEntry.toString();
        assertThat(body)
                .as("no other person's identifier")
                .doesNotContain(userId(HAEM_CHEM_HEAD).toString())
                .doesNotContain(HAEM_CHEM_HEAD);
        assertHoldsNothingOfTheFile(body, entrys, entrysFile);
        assertHoldsNothingOfTheFile(body, heads, headsFile);
    }

    /** E61 New (3), E93 (ii): they see the department and hold no import permission there. */
    @Test
    void aCallerWhoSeesTheDepartmentWithoutAnImportPermissionThereIsRefused() throws Exception {
        for (String user : List.of(DIRECTOR, ADMIN, HAEM_CHEM_VIEWER, VIEWER_HERE_ENTRY_ELSEWHERE)) {
            MvcResult result = list(user, "haem-chem", null);

            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(403);
            assertThat(json(result).has("items")).as(user).isFalse();
        }
        assertThat(list(VIEWER_HERE_ENTRY_ELSEWHERE, "serology", null)
                        .getResponse()
                        .getStatus())
                .as("control: the same login lists the department where it holds IMPORT_LOAD")
                .isEqualTo(200);
    }

    /**
     * E99, E93 (i): a department the caller cannot see and a code that names no department get the unknown department's
     * 404, equal to each other and, {@code instance} aside, to an export's answer for the code that names none.
     */
    @Test
    void aDepartmentTheCallerCannotSeeIsTheUnknownDepartment() throws Exception {
        MvcResult serology = list(HAEM_CHEM_ENTRY, "serology", null);
        MvcResult unknown = list(HAEM_CHEM_ENTRY, "no-such-department", null);
        MvcResult export = mockMvc.perform(get("/api/v1/exports/csv")
                        .param("department", "no-such-department")
                        .param("range", "30d")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(HAEM_CHEM_HEAD)))
                .andReturn();

        assertThat(serology.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(export.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(serology)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(unknown)).isEqualTo(withoutInstance(export));
        assertThat(serology.getResponse().getContentType())
                .isEqualTo(export.getResponse().getContentType());
    }

    /**
     * E99, E93 (iii): a department no profile names is queried like any other; it has no load today, while
     * Haematology/Chemistry has one, which its own staff are shown.
     */
    @Test
    void microbiologysOwnStaffGetTheirEmptyList() throws Exception {
        UUID haemChems = load(HAEM_CHEM, HAEM_CHEM_ENTRY, "STAGED", Instant.now());
        assertThat(listed(HAEM_CHEM_ENTRY, "haem-chem").at("/items/0/id").asString())
                .as("control: another department's load is there")
                .isEqualTo(haemChems.toString());

        JsonNode page = listed(MICRO_ENTRY, "micro");

        assertThat(page.get("items").isArray()).isTrue();
        assertThat(page.get("items")).isEmpty();
        assertThat(page.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void aRequestWithoutADepartmentOrWithABadCursorIsInvalid() throws Exception {
        MvcResult noDepartment = getAs(HAEM_CHEM_ENTRY, LOADS);
        MvcResult notACursor = list(HAEM_CHEM_ENTRY, "haem-chem", "not-a-cursor");
        MvcResult backwards = list(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                KeysetCursor.before(Instant.parse("2026-11-01T12:00:00Z"), UuidV7.next())
                        .encode());

        assertThat(noDepartment.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noDepartment).at("/errors/0/field").asString()).isEqualTo("department");
        for (MvcResult result : List.of(notACursor, backwards)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(400);
            assertThat(json(result).at("/errors/0/field").asString()).isEqualTo("cursor");
        }
    }

    /**
     * Keyset paging over more than two pages, three loads to an instant, so that at least one page ends between two loads
     * of the same instant, however many older loads the shared database keeps (50 is no multiple of three): walked by
     * {@code nextCursor}, the pages give every load of the department once, in the order of the time, then the id, newest
     * first. Serology's and Microbiology's loads stand among them, at the same instants and between them: none is given.
     */
    @Test
    void thePagesGiveEveryLoadOnceNewestFirst() throws Exception {
        Instant first = Instant.parse("2026-11-01T12:00:00Z");
        int made = 2 * ImportLoadsService.PAGE_SIZE + 5;
        List<UUID> ours = new ArrayList<>();
        for (int i = 0; i < made; i++) {
            ours.add(load(HAEM_CHEM, HAEM_CHEM_ENTRY, "REFUSED", first.plusSeconds(60L * (i / 3))));
        }
        List<String> others = new ArrayList<>();
        for (int minute : List.of(0, 10, 20, 34)) {
            Instant sameInstant = first.plusSeconds(60L * minute);
            others.add(load(SEROLOGY, SEROLOGY_ENTRY, "REFUSED", sameInstant).toString());
            others.add(load(SeededDepartments.MICRO_ID, MICRO_ENTRY, "REFUSED", sameInstant.plusSeconds(30))
                    .toString());
        }
        List<String> expected =
                jdbc.sql("""
                        SELECT CAST(id AS text) FROM import_batch WHERE department_id = :department
                         ORDER BY created_at DESC, id DESC
                        """).param("department", HAEM_CHEM).query(String.class).list();

        List<String> walked = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MvcResult result = list(HAEM_CHEM_ENTRY, "haem-chem", cursor);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            JsonNode page = json(result);
            assertThat(page.get("items").size()).isBetween(1, ImportLoadsService.PAGE_SIZE);
            page.get("items").forEach(load -> walked.add(load.get("id").asString()));
            cursor = page.get("nextCursor").isNull()
                    ? null
                    : page.get("nextCursor").asString();
            pages++;
        } while (cursor != null && pages <= expected.size());

        assertThat(walked).as("another department's load").doesNotContainAnyElementsOf(others);
        assertThat(pages).as("more than two pages").isGreaterThanOrEqualTo(3);
        assertThat(walked).containsExactlyElementsOf(expected);
        assertThat(walked).containsAll(ours.stream().map(UUID::toString).toList());
    }

    // ==== S5.10l: one load, and the lookup ====

    /** D322, E61: any holder of an import permission in the department reads any load of it, as the list shows it. */
    @Test
    void aLoadIsShownToEveryHolderOfAnImportPermissionInItsDepartment() throws Exception {
        CorpusFile file = SyntheticFiles.template("glucose");
        UUID load = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", file);

        for (String user : List.of(HAEM_CHEM_ENTRY, HAEM_CHEM_SENIOR, HAEM_CHEM_HEAD)) {
            MvcResult result = getAs(user, LOADS + "/" + load);

            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode body = json(result);
            assertThat(body)
                    .as("%s: as the list shows it", user)
                    .isEqualTo(listed(user, "haem-chem").at("/items/0"));
            assertThat(body.get("uploadedByYou").asBoolean()).as(user).isEqualTo(user.equals(HAEM_CHEM_ENTRY));
            assertHoldsNothingOfTheFile(result.getResponse().getContentAsString(), load, file);
        }
        assertThat(getAs(HAEM_CHEM_HEAD, LOADS + "/" + load).getResponse().getContentAsString())
                .as("no other person's identifier")
                .doesNotContain(userId(HAEM_CHEM_ENTRY).toString())
                .doesNotContain(HAEM_CHEM_ENTRY);
    }

    /**
     * E61, E88, E93 (iv): a load the caller may not see is the unknown id's 404, body for body: for the Director, the
     * Admin and a Viewer, who see its department; for E88's account, which also holds an import permission elsewhere; and
     * for another department's staff, who cannot see it, as a holder of the quality assurance role cannot.
     */
    @Test
    void aLoadTheCallerMayNotSeeIsTheUnknownLoad() throws Exception {
        UUID load = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", SyntheticFiles.template("glucose"));

        for (String user : List.of(
                DIRECTOR,
                ADMIN,
                QUALITY_ASSURANCE,
                HAEM_CHEM_VIEWER,
                VIEWER_HERE_ENTRY_ELSEWHERE,
                SEROLOGY_ENTRY,
                SEROLOGY_HEAD)) {
            assertIsTheUnknownLoad(getAs(user, LOADS + "/" + load), user);
        }
        assertIsTheUnknownLoad(getAs(HAEM_CHEM_ENTRY, LOADS + "/not-an-id"), "a text that is no id");
        assertThat(getAs(HAEM_CHEM_ENTRY, LOADS + "/" + load).getResponse().getStatus())
                .as("control: the load is there")
                .isEqualTo(200);
    }

    /**
     * The skipped branch (Erratum 7, E184): another department's load is the unknown load on every branch a faulty
     * handler might take without the lookup: a staged load, one already final, and one the caller itself created (as a
     * person who has since lost the department would find).
     */
    @Test
    void anotherDepartmentsLoadIsTheUnknownLoadWhateverItsStateAndWhoeverCreatedIt() throws Exception {
        List<String> forms = List.of("staged", "refused", "staged, with the caller as its creator");
        List<UUID> loads = serologysLoads();
        for (int i = 0; i < forms.size(); i++) {
            UUID load = loads.get(i);
            assertIsTheUnknownLoad(getAs(HAEM_CHEM_ENTRY, LOADS + "/" + load), "a Serology load, " + forms.get(i));
            assertThat(getAs(SEROLOGY_ENTRY, LOADS + "/" + load).getResponse().getStatus())
                    .as("control: Serology's own staff read it")
                    .isEqualTo(200);
        }
    }

    // ==== S5.10u: the lookup's value outside the request it was made in ====

    /**
     * E185: a load a lab head looked up answers in that scope (the control) and nowhere else: while the Director's scope
     * is open, who sees the department; in a task of the load's own department; and with no scope at all.
     */
    @Test
    void aFoundLoadAnswersNothingInAnotherScope() {
        UUID id = load(HAEM_CHEM, HAEM_CHEM_ENTRY, "STAGED", Instant.now());
        FoundLoad found = lookedUpBy(HAEM_CHEM_HEAD, id);

        try (AccessContextHolder.OpenScope director = AccessContextHolder.openUserScope(accessContextOf(DIRECTOR))) {
            assertAnswersNothing(found, "the Director's scope");
        }
        AccessContextHolder.runInDepartmentTask(
                HAEM_CHEM,
                "import-loads-test",
                Set.of(Permission.RESULT_READ),
                () -> assertAnswersNothing(found, "a task of the load's department"));
        assertAnswersNothing(found, "no scope");
    }

    /** E185: the check is by identity: the same lab head's later request, a newly built context, is refused too. */
    @Test
    void aFoundLoadAnswersNothingInALaterRequestOfTheSamePerson() {
        UUID id = load(HAEM_CHEM, HAEM_CHEM_ENTRY, "STAGED", Instant.now());
        FoundLoad found = lookedUpBy(HAEM_CHEM_HEAD, id);

        try (AccessContextHolder.OpenScope later = AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD))) {
            assertAnswersNothing(found, "the same person's later request");
        }
    }

    /**
     * E186: a job must not get the value, which says that a person may see the load. A task of the load's own department is
     * refused although it holds the import permission, and so is a system scope: as a fault of the code, not a 404.
     */
    @Test
    void theLookupRefusesAScopeWithNoPerson() {
        UUID id = load(HAEM_CHEM, HAEM_CHEM_ENTRY, "STAGED", Instant.now());
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        "import-loads-test",
                        Set.of(Permission.IMPORT_LOAD),
                        () -> transaction.executeWithoutResult(status -> lookup.require(id.toString()))))
                .as("a task of the load's department that holds IMPORT_LOAD")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ImportLoadLookup.NO_PERSON);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope(
                        "import-loads-test",
                        () -> transaction.executeWithoutResult(status -> lookup.require(id.toString()))))
                .as("a system scope")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ImportLoadLookup.NO_PERSON);
        assertThat(lookedUpBy(HAEM_CHEM_ENTRY, id))
                .as("control: a person's scope")
                .isNotNull();
    }

    /** The value for the load {@code id}, looked up in {@code user}'s scope, where it answers everything it holds. */
    private FoundLoad lookedUpBy(String user, UUID id) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(user))) {
            FoundLoad found = transaction.execute(status -> lookup.require(id.toString()));
            assertThat(found.id()).as("control: it answers in its own scope").isEqualTo(id);
            assertThat(found.departmentId()).isEqualTo(HAEM_CHEM);
            assertThat(found.row().status()).isEqualTo(BatchStatus.STAGED);
            assertThat(found.caller()).isEqualTo(userId(user));
            return found;
        }
    }

    private static void assertAnswersNothing(FoundLoad found, String where) {
        for (ThrowingCallable asked :
                List.<ThrowingCallable>of(found::id, found::departmentId, found::row, found::caller)) {
            assertThatThrownBy(asked)
                    .as(where)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(FoundLoad.OUTSIDE_ITS_REQUEST);
        }
    }

    // ==== helpers ====

    /** Serology's loads of the branches above: staged, refused, and staged by Haematology/Chemistry's Data entry. */
    List<UUID> serologysLoads() {
        Instant now = Instant.now();
        return List.of(
                load(SEROLOGY, SEROLOGY_ENTRY, "STAGED", now),
                load(SEROLOGY, SEROLOGY_ENTRY, "REFUSED", now),
                load(SEROLOGY, HAEM_CHEM_ENTRY, "STAGED", now));
    }

    /** {@code result} is, to the letter, the answer for an id no load has: 404 and one body. */
    void assertIsTheUnknownLoad(MvcResult result, String what) throws Exception {
        MvcResult unknown = getAs(HAEM_CHEM_ENTRY, LOADS + "/" + UUID.randomUUID());
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(result.getResponse().getStatus()).as(what).isEqualTo(404);
        assertThat(result.getResponse().getContentAsString())
                .as(what)
                .isEqualTo(unknown.getResponse().getContentAsString());
        assertThat(result.getResponse().getContentType())
                .as(what)
                .isEqualTo(unknown.getResponse().getContentType());
    }

    MvcResult list(String user, String department, String cursor) throws Exception {
        var request = get(LOADS)
                .param("department", department)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user));
        return mockMvc.perform(cursor == null ? request : request.param("cursor", cursor))
                .andReturn();
    }

    JsonNode listed(String user, String department) throws Exception {
        MvcResult result = list(user, department, null);
        assertThat(result.getResponse().getStatus()).as(user).isEqualTo(200);
        return json(result);
    }

    /** Uploads {@code file} as {@code user} and answers the id of the load recorded. */
    UUID upload(String user, String department, String test, CorpusFile file) throws Exception {
        MvcResult result = mockMvc.perform(post(LOADS)
                        .param("department", department)
                        .param("test", test)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user))
                        .contentType("text/csv")
                        .content(file.bytes()))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as("the case's upload").isEqualTo(201);
        return UUID.fromString(json(result).get("id").asString());
    }

    /**
     * {@code answer} holds neither the file's fingerprint (E64) nor any corpus accession number, with the control that
     * both are really stored for the load {@code id} (E142: what is looked for exists).
     */
    void assertHoldsNothingOfTheFile(String answer, UUID id, CorpusFile file) {
        String sha256 = ImportService.sha256(file.bytes());
        // Compared as a boolean, so that a red control prints neither fingerprint.
        boolean stored = jdbc.sql("SELECT file_sha256 FROM import_batch WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single()
                .equals(sha256);
        assertThat(stored)
                .as("control: the fingerprint the test computes is the stored one")
                .isTrue();
        List<String> numbers = jdbc.sql(
                        "SELECT accession_no FROM import_row WHERE batch_id = :id AND accession_no IS NOT NULL")
                .param("id", id)
                .query(String.class)
                .list();
        assertThat(numbers).as("control: the load's rows hold numbers").isNotEmpty();
        boolean holdsTheFingerprint = answer.contains(sha256);
        boolean holdsANumber = numbers.stream().anyMatch(answer::contains)
                || CorpusSamples.HAEM_CHEM.stream().anyMatch(sample -> answer.contains(sample.accessionNo()));
        assertThat(holdsTheFingerprint).as("the fingerprint in the answer").isFalse();
        assertThat(holdsANumber).as("an accession number in the answer").isFalse();
    }

    /** A load written by SQL ({@link UploadFixtures#load}), created by the login {@code creator}. */
    UUID load(UUID department, String creator, String status, Instant createdAt) {
        return UploadFixtures.load(jdbc, department, userId(creator), status, createdAt);
    }

    JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) json(result);
        body.remove("instance");
        return body;
    }
}
