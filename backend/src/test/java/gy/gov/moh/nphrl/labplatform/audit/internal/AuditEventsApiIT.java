package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefused;
import gy.gov.moh.nphrl.labplatform.identity.UserLogins;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /api/v1/audit-events} (plan S3.5, D55) through the real API on PostgreSQL 17.
 *
 * <ul>
 *   <li><b>Who:</b> holders of {@code AUDIT_READ} through an all-departments grant (Admin, Director). Lab heads and
 *       data entry get 403, also a lab head whose role is given {@code AUDIT_READ} for a moment (a department grant
 *       never gives it).
 *   <li><b>What:</b> every department's rows, a test-only restricted department included (the Admin sees them too:
 *       the audit log is not narrowed by restricted departments), plus the rows that belong to no department; filters
 *       by department, action and Guyana calendar days, fixed-size pages with totals, newest first.
 *   <li><b>Metadata only:</b> mixed fixtures whose diffs hold a patient code, an accession number and result values
 *       never show any of them, nor an entity id or event id.
 * </ul>
 *
 * <p>Own Spring context and database (the property below separates it), so the restricted department and the
 * temporary role change never reach the shared database. Fixture rows use far-future Guyana days of their own
 * ({@link #nextDay()}); every assertion selects by those days. Synthetic only: role logins, generated codes.
 */
@TestPropertySource(properties = "labplatform.test.fixture=audit-events")
class AuditEventsApiIT extends DepartmentIsolationIT {

    static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");
    static final String RESTRICTED_CODE = "restricted-fixture";
    static final String RESTRICTED_NAME = "Restricted fixture (test only)";
    static final String RESTRICTED_HEAD = "restricted.head";
    static final String RESTRICTED_ENTRY = "restricted.entry";

    private static final String AUDIT = "/api/v1/audit-events";
    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");
    private static final LocalDate FIRST_FIXTURE_DAY = LocalDate.of(2031, 1, 1);
    private static final AtomicInteger DAYS = new AtomicInteger();

    /** Every row's exact fields (M3.7a added {@code actorKind}); one constant shared with {@code OpenApiSpecIT}. */
    private static final Set<String> ROW_FIELDS = AuditRowFields.FIELDS;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuditEventService service;

    @Autowired
    private UserLogins logins;

    @Autowired
    private DepartmentDirectory departmentDirectory;

    @Autowired
    private AuditEventRepository events;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void restrictedDepartmentFixture() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, :name, 'SENSITIVE', true, false, false)
                        ON CONFLICT (id) DO NOTHING
                        """)
                .param("id", RESTRICTED)
                .param("code", RESTRICTED_CODE)
                .param("name", RESTRICTED_NAME)
                .update();
        user(RESTRICTED_HEAD, "LAB_HEAD", RESTRICTED);
        user(RESTRICTED_ENTRY, "DATA_ENTRY", RESTRICTED);
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    // ---- who ----

    @Test
    void labHeadsAndDataEntryAreRefusedWithAProblem() throws Exception {
        for (String user : List.of(
                HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY, RESTRICTED_HEAD, RESTRICTED_ENTRY)) {
            // M1.19: the last query also sent a negative page number before; the removed parameter is not sent here.
            for (String query : List.of("", "?department=haem-chem", "?department=nope&from=bad")) {
                MvcResult refused = getAs(user, AUDIT + query);
                assertThat(refused.getResponse().getStatus()).as(user + query).isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(refused.getResponse().getContentAsString()).doesNotContain("occurredAt");
            }
        }
        MvcResult anonymous = mockMvc.perform(get(AUDIT)).andReturn();
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
    }

    /**
     * A department grant never gives AUDIT_READ (D55, S3b.1): with AUDIT_READ added to the Lab head role for a moment,
     * a lab head (whose only grant is a department grant) is still refused, at the HTTP gate and in the service.
     */
    @Test
    void aDepartmentGrantNeverGivesAuditReadEvenIfItsRoleHoldsIt() throws Exception {
        String grant = """
                INSERT INTO role_permission (role_id, permission_id)
                SELECT r.id, p.id FROM role r, permission p WHERE r.code = 'LAB_HEAD' AND p.code = 'AUDIT_READ'
                ON CONFLICT DO NOTHING
                """;
        String revoke = """
                DELETE FROM role_permission
                 WHERE role_id = (SELECT id FROM role WHERE code = 'LAB_HEAD')
                   AND permission_id = (SELECT id FROM permission WHERE code = 'AUDIT_READ')
                """;
        try {
            assertThat(jdbc.sql(grant).update()).isOne();
            identityLookup.evictAll();

            for (String head : List.of(HAEM_CHEM_HEAD, SEROLOGY_HEAD, RESTRICTED_HEAD)) {
                assertThat(accessContextOf(head).hasGlobalPermission(Permission.AUDIT_READ))
                        .as(head)
                        .isFalse();
                assertThat(accessContextOf(head).hasPermission(Permission.AUDIT_READ))
                        .as(head)
                        .isFalse();
                assertThat(getAs(head, AUDIT).getResponse().getStatus())
                        .as(head)
                        .isEqualTo(403);
            }
        } finally {
            jdbc.sql(revoke).update();
            identityLookup.evictAll();
        }
        assertThat(getAs(DIRECTOR, AUDIT).getResponse().getStatus()).isEqualTo(200);
    }

    /**
     * Behind the HTTP gate: the service and the login lookup require AUDIT_READ from an all-departments grant
     * themselves (fail closed), so a department grant whose permissions include AUDIT_READ, or an all-departments grant
     * without it, is refused before anything is read.
     */
    @Test
    void theServiceAndTheLoginLookupRequireAGlobalAuditRead() {
        DepartmentCatalog catalog = DepartmentCatalog.of(departmentDirectory.findAll());
        UUID someone = userId(HAEM_CHEM_ENTRY);
        List<AccessContext> refused = List.of(
                AccessContext.forUser(
                        userId(HAEM_CHEM_HEAD),
                        List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.allOf(Permission.class))),
                        catalog),
                AccessContext.forUser(
                        userId(ADMIN),
                        List.of(AccessContext.Grant.allDepartments(
                                EnumSet.complementOf(EnumSet.of(Permission.AUDIT_READ)))),
                        catalog));
        for (AccessContext context : refused) {
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
                assertThatThrownBy(() -> service.list(null, null, null, null, null, null))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> logins.loginsOf(List.of(someone))).isInstanceOf(AccessDeniedException.class);
            }
        }
        assertThatThrownBy(() -> logins.loginsOf(List.of(someone)))
                .as("no scope at all")
                .isInstanceOf(IllegalStateException.class);

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(ADMIN))) {
            assertThat(logins.loginsOf(List.of(someone))).containsExactly(Map.entry(someone, HAEM_CHEM_ENTRY));
            assertThat(service.list(null, null, null, null, null, null).size()).isEqualTo(AuditEventQuery.PAGE_SIZE);
        }
    }

    // ---- what ----

    @Test
    void adminAndDirectorSeeEveryDepartmentRestrictedIncludedAndTheRowsOfNone() throws Exception {
        LocalDate day = nextDay();
        insert(at(day, 9), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(at(day, 10), SEROLOGY_ENTRY, "SAMPLE_REGISTERED", "SAMPLE", SEROLOGY, "{}");
        insert(at(day, 11), RESTRICTED_ENTRY, "RESULT_RECORDED", "RESULT", RESTRICTED, "{}");
        insert(at(day, 12), null, "QC_RUN_REOPENED", "QC_RUN", null, "{}");

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?from=" + day + "&to=" + day);

            assertThat(page.get("size").asInt()).isEqualTo(AuditEventQuery.PAGE_SIZE);
            assertThat(page.get("totalItems").asLong()).isEqualTo(4);
            assertThat(page.get("nextCursor").isNull()).as("one page").isTrue();
            assertNoOffsetFields(page);
            List<String> filterDepartments = new ArrayList<>();
            page.get("departments").forEach(each -> {
                assertThat(each.propertyNames()).containsExactlyInAnyOrder("code", "name");
                filterDepartments.add(each.get("code").asString());
            });
            assertThat(filterDepartments)
                    .as("every department for the filter, the restricted one included, by code")
                    .contains("haem-chem", "serology", RESTRICTED_CODE)
                    .isSorted();
            List<JsonNode> items = items(page);
            assertThat(items).hasSize(4);

            assertRow(items.get(0), at(day, 12), null, "QC_RUN_REOPENED", "QC_RUN", null, null);
            assertRow(
                    items.get(1),
                    at(day, 11),
                    RESTRICTED_ENTRY,
                    "RESULT_RECORDED",
                    "RESULT",
                    RESTRICTED_CODE,
                    RESTRICTED_NAME);
            assertRow(items.get(2), at(day, 10), SEROLOGY_ENTRY, "SAMPLE_REGISTERED", "SAMPLE", "serology", "Serology");
            assertThat(items.get(3).get("department").get("code").asString()).isEqualTo("haem-chem");
            assertThat(items.get(3).get("actor").asString()).isEqualTo(HAEM_CHEM_ENTRY);

            JsonNode restricted = ok(reader, AUDIT + "?department=" + RESTRICTED_CODE + "&from=" + day + "&to=" + day);
            assertThat(restricted.get("totalItems").asLong()).as(reader).isOne();
            assertThat(items(restricted).getFirst().get("actor").asString()).isEqualTo(RESTRICTED_ENTRY);
        }
        assertThat(accessContextOf(ADMIN).canSeeDepartment(RESTRICTED))
                .as("the Admin cannot see the restricted department's data, only its audit metadata (D55)")
                .isFalse();
    }

    /**
     * Main-application plan, stage 6, M6.1 (Erratum 1 to 5e, E9): a reference release's audit row, a system row of no
     * department written by the configuration load, is read by the Admin and the Director (D55) and by no lab head.
     * {@code ReferenceReleaseLoaderIT}'s first case pins that the loader writes exactly these columns. The action filter
     * is parsed by name against {@code AuditAction}'s values, so without the value the request answers 400.
     */
    @Test
    void theAdminAndTheDirectorSeeAReferenceReleaseRowWithNoActorAndNoDepartment() throws Exception {
        LocalDate day = nextDay();
        insert(
                at(day, 9),
                null,
                "REFERENCE_RELEASE_LOADED",
                "REFERENCE_RELEASE",
                UUID.randomUUID(),
                null,
                """
                {"kind": "MARKERS", "release": 1, "checksum": "%s", "added": 0, "changed": 0, "retired": 0,
                 "approvedByRole": "BIOINFORMATICS_OFFICER", "approvedOn": "2026-12-21", "confirmed": false,
                 "source": "config-load"}""".formatted("0".repeat(64)));
        String query = AUDIT + "?action=REFERENCE_RELEASE_LOADED&from=" + day + "&to=" + day;

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, query);

            assertThat(page.get("totalItems").asLong()).as(reader).isOne();
            JsonNode row = items(page).getFirst();
            assertThat(row.propertyNames()).as(reader).containsExactlyInAnyOrderElementsOf(ROW_FIELDS);
            assertThat(row.get("action").asString()).isEqualTo("REFERENCE_RELEASE_LOADED");
            assertThat(row.get("entityType").asString()).isEqualTo("REFERENCE_RELEASE");
            assertThat(row.get("actor").isNull()).as("a system row: no actor").isTrue();
            assertThat(row.get("department").isNull())
                    .as("reference data: no department")
                    .isTrue();
        }
        assertThat(getAs(HAEM_CHEM_HEAD, query).getResponse().getStatus())
                .as("a lab head reads no audit row")
                .isEqualTo(403);
    }

    @Test
    void filtersByDepartmentActionAndGuyanaDaysCombine() throws Exception {
        LocalDate day = nextDay();
        Instant start = day.atStartOfDay(GUYANA).toInstant();
        Instant nextStart = day.plusDays(1).atStartOfDay(GUYANA).toInstant();
        insert(start.minusNanos(1_000), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(start, HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(start.plusSeconds(60), SEROLOGY_ENTRY, "RESULT_RECORDED", "RESULT", SEROLOGY, "{}");
        insert(start.plusSeconds(120), HAEM_CHEM_HEAD, "EXPORT_CREATED", "EXPORT", HAEM_CHEM, "{}");
        insert(nextStart.minusNanos(1_000), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(nextStart, HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        String oneDay = "&from=" + day + "&to=" + day;

        assertThat(total(ok(DIRECTOR, AUDIT + "?from=" + day + "&to=" + day))).isEqualTo(4);
        assertThat(total(ok(DIRECTOR, AUDIT + "?from=" + day.minusDays(1) + "&to=" + day.plusDays(1))))
                .isEqualTo(6);
        assertThat(total(ok(ADMIN, AUDIT + "?department=haem-chem" + oneDay))).isEqualTo(3);
        assertThat(total(ok(ADMIN, AUDIT + "?department=haem-chem&action=RESULT_RECORDED" + oneDay)))
                .isEqualTo(2);
        assertThat(total(ok(ADMIN, AUDIT + "?action=RESULT_RECORDED" + oneDay))).isEqualTo(3);
        assertThat(total(ok(ADMIN, AUDIT + "?department=serology&action=EXPORT_CREATED" + oneDay)))
                .isZero();

        JsonNode exports = ok(DIRECTOR, AUDIT + "?action=EXPORT_CREATED" + oneDay);
        assertThat(items(exports))
                .singleElement()
                .satisfies(row -> assertRow(
                        row, start.plusSeconds(120), HAEM_CHEM_HEAD, "EXPORT_CREATED", "EXPORT", "haem-chem", null));

        // Open-ended ranges: from alone and to alone.
        List<Instant> fromDay = times(ok(DIRECTOR, AUDIT + "?department=haem-chem&from=" + day));
        assertThat(fromDay).contains(nextStart, start).doesNotContain(start.minusNanos(1_000));
        List<Instant> toDay = times(ok(DIRECTOR, AUDIT + "?department=haem-chem&to=" + day));
        assertThat(toDay).contains(start, start.minusNanos(1_000)).doesNotContain(nextStart);
    }

    @Test
    void pagesHaveAFixedSizeAndTotalsNewestFirst() throws Exception {
        LocalDate day = nextDay();
        int rows = AuditEventQuery.PAGE_SIZE + 1;
        Instant first = at(day, 8);
        for (int i = 0; i < rows; i++) {
            insert(first.plusSeconds(i), SEROLOGY_ENTRY, "RESULT_RECORDED", "RESULT", SEROLOGY, "{}");
        }
        String range = "from=" + day + "&to=" + day;

        // M1.19: the second page by its cursor (it was the second page by number; the third, past the end, is now the
        // second page's null nextCursor).
        JsonNode page0 = ok(ADMIN, AUDIT + "?" + range);
        JsonNode page1 = ok(
                ADMIN,
                AUDIT + "?" + range + "&cursor=" + page0.get("nextCursor").asString());

        for (JsonNode page : List.of(page0, page1)) {
            assertThat(page.get("totalItems").asLong()).isEqualTo(rows);
            assertThat(page.get("size").asInt()).isEqualTo(AuditEventQuery.PAGE_SIZE);
            assertNoOffsetFields(page);
        }
        assertThat(page0.get("previousCursor").isNull()).isTrue();
        assertThat(page1.get("nextCursor").isNull())
                .as("nothing past the second page")
                .isTrue();
        assertThat(items(page0)).hasSize(AuditEventQuery.PAGE_SIZE);
        assertThat(items(page1)).hasSize(1);
        List<Instant> all = new ArrayList<>(times(page0));
        all.addAll(times(page1));
        List<Instant> expected = new ArrayList<>();
        for (int i = rows - 1; i >= 0; i--) {
            expected.add(first.plusSeconds(i));
        }
        assertThat(all).as("newest first across pages, each row once").containsExactlyElementsOf(expected);
    }

    /**
     * Rows with the same time are ordered by id, newest (largest) first, so paging is stable (S3.5 Codex review, round
     * 1): more than a page of rows share one timestamp, each told apart by its entity type, and the pages together list
     * every one exactly once, in PostgreSQL's uuid order (the order of the lowercase hex text) descending.
     */
    @Test
    void rowsWithTheSameTimeArePagedByIdDescendingWithoutGapsOrRepeats() throws Exception {
        LocalDate day = nextDay();
        Instant same = at(day, 14);
        int rows = AuditEventQuery.PAGE_SIZE + 10;
        java.util.TreeMap<String, String> entityTypeById = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
        for (int i = 0; i < rows; i++) {
            UUID id = UUID.randomUUID();
            String entityType = "TIE_" + i;
            entityTypeById.put(id.toString(), entityType);
            insertWithId(id, same, entityType);
        }
        String range = "from=" + day + "&to=" + day;

        // M1.19: the second page by its cursor (it was the second page by number).
        JsonNode page0 = ok(ADMIN, AUDIT + "?" + range);
        JsonNode page1 = ok(
                ADMIN,
                AUDIT + "?" + range + "&cursor=" + page0.get("nextCursor").asString());

        assertThat(total(page0)).isEqualTo(rows);
        assertThat(page1.get("nextCursor").isNull()).isTrue();
        assertThat(items(page0)).hasSize(AuditEventQuery.PAGE_SIZE);
        List<String> listed = new ArrayList<>();
        for (JsonNode page : List.of(page0, page1)) {
            items(page).forEach(row -> {
                assertThat(Instant.parse(row.get("occurredAt").asString())).isEqualTo(same);
                listed.add(row.get("entityType").asString());
            });
        }
        assertThat(listed)
                .as("id descending across both pages, each row once")
                .containsExactlyElementsOf(entityTypeById.values());
    }

    /**
     * Metadata only (plan S3.5, D55): rows whose diffs hold a patient code, an accession number, result values and
     * free text, with entity ids of samples and results, never show any of them.
     */
    @Test
    void responsesCarryMetadataOnlyNeverTheDiffValuesOrIdentifiers() throws Exception {
        LocalDate day = nextDay();
        DepartmentRows haemChemRows = departmentRows(HAEM_CHEM);
        DepartmentRows serologyRows = departmentRows(SEROLOGY);
        String patientCode = jdbc.sql("SELECT patient_code FROM patient WHERE id = :id")
                .param("id", haemChemRows.patientId())
                .query(String.class)
                .single();
        String accessionNo = jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", serologyRows.sampleId())
                .query(String.class)
                .single();
        String value = "9.87654";
        String freeText = "Recalibrated analyser zx-audit-text";
        List<UUID> eventIds = List.of(
                insert(
                        at(day, 9),
                        HAEM_CHEM_ENTRY,
                        "SAMPLE_REGISTERED",
                        "SAMPLE",
                        haemChemRows.sampleId(),
                        HAEM_CHEM,
                        "{\"patientCode\": \"" + patientCode + "\", \"patientId\": \"" + haemChemRows.patientId()
                                + "\"}"),
                insert(
                        at(day, 10),
                        SEROLOGY_ENTRY,
                        "RESULT_RECORDED",
                        "RESULT",
                        serologyRows.resultId(),
                        SEROLOGY,
                        "{\"accessionNo\": \"" + accessionNo + "\", \"value\": " + value + ", \"interpretation\": "
                                + "{\"before\": null, \"after\": \"POS\"}}"),
                insert(
                        at(day, 11),
                        RESTRICTED_ENTRY,
                        "QC_CORRECTIVE_ACTION_RECORDED",
                        "QC_RUN",
                        UUID.randomUUID(),
                        RESTRICTED,
                        "{\"text\": \"" + freeText + "\", \"reading\": 104}"),
                insert(at(day, 12), null, "EXPORT_CREATED", "EXPORT", null, null, "{\"rowCount\": 731}"));
        List<String> forbidden = new ArrayList<>(List.of(
                patientCode,
                accessionNo,
                value,
                freeText,
                "POS",
                "104",
                "731",
                "diff",
                "entityId",
                "eventId",
                haemChemRows.sampleId().toString(),
                haemChemRows.patientId().toString(),
                serologyRows.resultId().toString()));
        eventIds.forEach(id -> forbidden.add(id.toString()));

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            for (String query : List.of(
                    "?from=" + day + "&to=" + day,
                    "?department=haem-chem&from=" + day + "&to=" + day,
                    "?action=RESULT_RECORDED&from=" + day + "&to=" + day)) {
                MvcResult result = getAs(reader, AUDIT + query);
                assertThat(result.getResponse().getStatus()).isEqualTo(200);
                String body = result.getResponse().getContentAsString();
                for (String secret : forbidden) {
                    assertThat(body)
                            .as("%s %s must not contain a diff value or identifier", reader, query)
                            .doesNotContain(secret);
                }
                for (JsonNode row : items(json(result))) {
                    assertThat(row.propertyNames()).containsExactlyInAnyOrderElementsOf(ROW_FIELDS);
                    if (!row.get("department").isNull()) {
                        assertThat(row.get("department").propertyNames()).containsExactlyInAnyOrder("code", "name");
                    }
                }
            }
            assertThat(total(ok(reader, AUDIT + "?from=" + day + "&to=" + day))).isEqualTo(4);
        }
    }

    @Test
    void invalidParametersAreFieldProblemsThatNeverEchoTheValue() throws Exception {
        record Case(String query, String field) {}
        List<Case> cases = List.of(
                new Case("?department=P-7F3K9Q", "department"),
                new Case("?department=Haem-Chem", "department"),
                new Case("?action=NPHRL-261116-0042", "action"),
                new Case("?action=result_recorded", "action"),
                new Case("?from=2026-02-30", "from"),
                new Case("?to=17/11/2026", "to"),
                new Case("?from=2026-11-17&to=2026-11-16", "to"));
        // M1.19: the two page-number cases moved to everyFormOfTheRemovedPageNumberIsRefused.
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            for (Case each : cases) {
                MvcResult result = getAs(reader, AUDIT + each.query());
                assertThat(result.getResponse().getStatus()).as(each.query()).isEqualTo(400);
                assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
                JsonNode problem = json(result);
                assertThat(problem.get("errors"))
                        .as(each.query())
                        .singleElement()
                        .satisfies(error ->
                                assertThat(error.get("field").asString()).isEqualTo(each.field()));
                String body = result.getResponse().getContentAsString();
                assertThat(body)
                        .doesNotContain("P-7F3K9Q")
                        .doesNotContain("NPHRL-")
                        .doesNotContain("abc");
            }
        }
    }

    /** End to end: a real audited action (an export) shows up with its actor's role login and department. */
    @Test
    void aRealAuditedActionIsListedWithItsActorAndDepartment() throws Exception {
        LocalDate today = LocalDate.now(GUYANA);
        MvcResult export = getAs(HAEM_CHEM_HEAD, "/api/v1/exports/csv?department=haem-chem&range=7d");
        assertThat(export.getResponse().getStatus()).isEqualTo(200);

        JsonNode page = ok(
                DIRECTOR,
                AUDIT + "?department=haem-chem&action=EXPORT_CREATED&from=" + today.minusDays(1) + "&to="
                        + today.plusDays(1));
        JsonNode newest = items(page).getFirst();
        assertThat(newest.get("actor").asString()).isEqualTo(HAEM_CHEM_HEAD);
        assertThat(newest.get("action").asString()).isEqualTo("EXPORT_CREATED");
        assertThat(newest.get("entityType").asString()).isEqualTo("EXPORT");
        assertThat(newest.get("department").get("name").asString()).isEqualTo("Haematology/Chemistry");
        assertThat(page.toString()).doesNotContain("rowCount").doesNotContain("csv");
    }

    // ---- keyset paging (plan M1.12) ----
    //
    // The rows of these tests are told apart by their entity type, unique within the test's day ({@link #nextDay()},
    // from 2031, three days apart), since a row of the page carries no id (metadata only). Expected pages are read from
    // the database in the list's order (occurred_at, then id as PostgreSQL orders uuids, newest first).

    @Test
    void aCursorWalkForwardAndBackOver130RowsGivesEveryRowOnceAndInOrder() throws Exception {
        LocalDate day = nextDay();
        for (int i = 0; i < 130; i++) {
            insertKeyed(at(day, 1).plusSeconds(60L * i), SEROLOGY_ENTRY, "RESULT_RECORDED", SEROLOGY, "WALK_" + i);
        }
        String query = "from=" + day + "&to=" + day;
        List<String> expected = expectedTypes(day, null, null, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(130);

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            List<JsonNode> forward = walkForward(reader, query);
            assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allTypes(forward)).as("forward, %s", reader).isEqualTo(expected);
            assertEnds(forward);
            for (JsonNode page : forward) {
                assertThat(total(page)).isEqualTo(130);
                assertThat(page.get("size").asInt()).isEqualTo(AuditEventQuery.PAGE_SIZE);
            }

            List<JsonNode> backward = walkBackward(reader, query, forward.getLast());
            assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allTypes(backward)).as("backward, %s", reader).isEqualTo(expected);
            assertEnds(backward);
        }
    }

    @Test
    void sixtyRowsWithOneTimePageByTheIdWithoutGapsOrRepeats() throws Exception {
        LocalDate day = nextDay();
        Instant same = at(day, 14);
        for (int i = 0; i < 60; i++) {
            insertKeyed(same, SEROLOGY_ENTRY, "RESULT_RECORDED", SEROLOGY, "SAME_" + i);
        }
        String query = "from=" + day + "&to=" + day;
        List<String> expected = expectedTypes(day, null, null, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(60);

        List<JsonNode> forward = walkForward(ADMIN, query);
        assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 10);
        assertThat(allTypes(forward)).as("forward").isEqualTo(expected);
        assertEnds(forward);
        forward.forEach(page -> assertThat(times(page)).containsOnly(same));

        List<JsonNode> backward = walkBackward(ADMIN, query, forward.getLast());
        assertThat(allTypes(backward)).as("backward").isEqualTo(expected);
        assertEnds(backward);
    }

    /**
     * Every filter holds on every cursor page, for the Admin and the Director alike (D55): the department filter, the
     * action filter, both, a restricted department, and none (every department's rows, the restricted one included,
     * and the rows of none).
     */
    @Test
    void theFiltersHoldOnEveryCursorPageAndBothReadersSeeEveryDepartment() throws Exception {
        LocalDate day = mixedDay();
        String range = "&from=" + day + "&to=" + day;
        record Filter(String department, UUID departmentId, String action, int rows, int pages) {}
        List<Filter> filters = List.of(
                new Filter(null, null, null, 120, 3),
                new Filter("haem-chem", HAEM_CHEM, null, 90, 2),
                new Filter(null, null, "RESULT_RECORDED", 75, 2),
                new Filter("haem-chem", HAEM_CHEM, "RESULT_RECORDED", 60, 2),
                new Filter(RESTRICTED_CODE, RESTRICTED, null, 15, 1));

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            for (Filter filter : filters) {
                String query = (filter.department() == null ? "" : "department=" + filter.department() + "&")
                        + (filter.action() == null ? "" : "action=" + filter.action() + "&")
                        + range.substring(1);
                List<String> expected =
                        expectedTypes(day, filter.departmentId(), filter.action(), null, Integer.MAX_VALUE);
                assertThat(expected).as(query).hasSize(filter.rows());

                List<JsonNode> forward = walkForward(reader, query);
                List<JsonNode> backward = walkBackward(reader, query, forward.getLast());

                assertThat(forward).as(query).hasSize(filter.pages());
                assertThat(allTypes(forward))
                        .as("forward, %s, %s", reader, query)
                        .isEqualTo(expected);
                assertThat(allTypes(backward))
                        .as("backward, %s, %s", reader, query)
                        .isEqualTo(expected);
                assertEnds(forward);
                assertEnds(backward);
                for (JsonNode page : concat(forward, backward)) {
                    assertThat(total(page)).as(query).isEqualTo(filter.rows());
                    for (JsonNode row : items(page)) {
                        assertThat(row.propertyNames()).containsExactlyInAnyOrderElementsOf(ROW_FIELDS);
                        if (filter.department() != null) {
                            assertThat(row.at("/department/code").asString()).isEqualTo(filter.department());
                        }
                        if (filter.action() != null) {
                            assertThat(row.get("action").asString()).isEqualTo(filter.action());
                        }
                    }
                }
                if (filter.department() == null && filter.action() == null) {
                    List<String> departments = new ArrayList<>();
                    forward.forEach(page -> items(page)
                            .forEach(row -> departments.add(
                                    row.get("department").isNull()
                                            ? "none"
                                            : row.at("/department/code").asString())));
                    assertThat(departments)
                            .as("%s reads every department's rows on cursor pages (D55)", reader)
                            .contains("haem-chem", RESTRICTED_CODE, "none");
                }
            }
        }
    }

    @Test
    void aCursorReplayedUnderAnotherFilterReturnsOnlyRowsOfTheNewFilter() throws Exception {
        LocalDate day = mixedDay();
        String range = "from=" + day + "&to=" + day;
        JsonNode first = ok(DIRECTOR, AUDIT + "?" + range);
        String cursor = first.get("nextCursor").asString();
        KeysetCursor position = KeysetCursor.decode(cursor);

        JsonNode haemChem = ok(DIRECTOR, AUDIT + "?department=haem-chem&" + range + "&cursor=" + cursor);
        JsonNode reopened = ok(DIRECTOR, AUDIT + "?action=QC_RUN_REOPENED&" + range + "&cursor=" + cursor);

        assertThat(types(haemChem))
                .isEqualTo(expectedTypes(day, HAEM_CHEM, null, position, AuditEventQuery.PAGE_SIZE))
                .isNotEmpty()
                .doesNotContainAnyElementsOf(types(first));
        items(haemChem)
                .forEach(
                        row -> assertThat(row.at("/department/code").asString()).isEqualTo("haem-chem"));
        assertThat(types(reopened))
                .isEqualTo(expectedTypes(day, null, "QC_RUN_REOPENED", position, AuditEventQuery.PAGE_SIZE))
                .isNotEmpty()
                .doesNotContainAnyElementsOf(types(first));
        items(reopened).forEach(row -> {
            assertThat(row.get("action").asString()).isEqualTo("QC_RUN_REOPENED");
            assertThat(row.get("department").isNull()).isTrue();
        });
        // Every filter applies to the count as well; the cursor does not.
        assertThat(total(haemChem)).isEqualTo(90);
        assertThat(total(reopened)).isEqualTo(15);
    }

    /**
     * A forged cursor is only a position: placed on a restricted department's row, on a row of another day or on a row
     * that does not exist, it returns only rows of the request's filters and days, the nearest ones beyond it.
     */
    @Test
    void aForgedCursorReturnsOnlyRowsOfTheFiltersBeyondItsPosition() throws Exception {
        LocalDate day = mixedDay();
        String range = "&from=" + day + "&to=" + day;
        UUID restrictedRow = rowIdOf(day, "MIX_11");
        Instant restrictedTime = occurredAt(restrictedRow);

        for (KeysetCursor forged : List.of(
                KeysetCursor.after(restrictedTime, restrictedRow),
                KeysetCursor.before(restrictedTime, restrictedRow))) {
            JsonNode page = ok(ADMIN, AUDIT + "?department=haem-chem" + range + "&cursor=" + forged.encode());
            assertThat(types(page))
                    .isNotEmpty()
                    .isEqualTo(expectedTypes(day, HAEM_CHEM, null, forged, AuditEventQuery.PAGE_SIZE));
            items(page)
                    .forEach(row ->
                            assertThat(row.at("/department/code").asString()).isEqualTo("haem-chem"));
        }

        // A position on the next day's start, newer than every row of the window: the window's newest 50 rows only.
        KeysetCursor nextDay = KeysetCursor.after(at(day.plusDays(1), 0), new UUID(-1, -1));
        JsonNode fromAnotherDay = ok(DIRECTOR, AUDIT + "?" + range.substring(1) + "&cursor=" + nextDay.encode());
        assertThat(types(fromAnotherDay))
                .isEqualTo(expectedTypes(day, null, null, null, AuditEventQuery.PAGE_SIZE))
                .allMatch(type -> type.startsWith("MIX_"));
        assertThat(fromAnotherDay.get("previousCursor").isNull()).isTrue();

        // A row that does not exist, between two rows of the window.
        KeysetCursor nowhere = KeysetCursor.before(at(day, 1).plusSeconds(30), UUID.randomUUID());
        JsonNode beforeNowhere = ok(DIRECTOR, AUDIT + "?" + range.substring(1) + "&cursor=" + nowhere.encode());
        assertThat(types(beforeNowhere))
                .isEqualTo(expectedTypes(day, null, null, nowhere, AuditEventQuery.PAGE_SIZE))
                .hasSize(AuditEventQuery.PAGE_SIZE);
    }

    /**
     * D55 on cursor pages: only the Admin and the Director read the audit log. Every other login gets 403 with a valid
     * cursor, a forged one and a malformed one alike (the permission is checked before any parameter), and the refusal
     * holds no row.
     */
    @Test
    void everyOtherLoginGets403OnACursorPageWhateverTheCursor() throws Exception {
        LocalDate day = mixedDay();
        String range = "from=" + day + "&to=" + day;
        String valid = ok(ADMIN, AUDIT + "?" + range).get("nextCursor").asString();
        String forged = KeysetCursor.after(at(day, 3), rowIdOf(day, "MIX_11")).encode();

        for (String user : List.of(
                HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY, RESTRICTED_HEAD, RESTRICTED_ENTRY)) {
            for (String cursor : List.of(valid, forged, "P-7F3K9Q")) {
                MvcResult refused = getAs(user, AUDIT + "?" + range + "&cursor=" + cursor);
                assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(refused.getResponse().getContentAsString())
                        .doesNotContain("occurredAt")
                        .doesNotContain("MIX_")
                        .doesNotContain("P-7F3K9Q");
            }
        }
        MvcResult anonymous = mockMvc.perform(get(AUDIT + "?cursor=" + valid)).andReturn();
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
    }

    /**
     * M1.19: the page number is gone. For both audit readers every form of it is refused with one field error and the
     * fixed message, alone, beside valid filters and beside a valid cursor; the same request without it is answered.
     * As for every invalid parameter of this list, the permission check comes first: a lab head who sends it is
     * refused with 403, never told about the parameter.
     */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() throws Exception {
        LocalDate day = mixedDay();
        String range = "from=" + day + "&to=" + day;
        JsonNode first = ok(ADMIN, AUDIT + "?" + range);
        String cursor = first.get("nextCursor").asString();

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
                assertOffsetPageRefused(reader, AUDIT + "?" + obsolete);
                assertOffsetPageRefused(reader, AUDIT + "?" + range + "&department=serology&" + obsolete);
                assertOffsetPageRefused(reader, AUDIT + "?" + range + "&cursor=" + cursor + "&" + obsolete);
            }
        }
        assertThat(types(ok(ADMIN, AUDIT + "?" + range + "&cursor=" + cursor))).hasSize(AuditEventQuery.PAGE_SIZE);
        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            MvcResult refused = getAs(HAEM_CHEM_HEAD, AUDIT + "?" + obsolete);
            assertThat(refused.getResponse().getStatus()).as("a lab head").isEqualTo(403);
            assertThat(refused.getResponse().getContentAsString())
                    .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE);
        }
    }

    /**
     * M1.19, the order of checks inside the service (added at M1.19's gate). Over HTTP the controller's coarse gate
     * already refuses everyone without a global {@code AUDIT_READ} (a department grant never adds it to the
     * authorities: {@link #aDepartmentGrantNeverGivesAuditReadEvenIfItsRoleHoldsIt}), so the case above cannot see
     * where the service parses the query. Behind that gate, in the two scopes the service must refuse (a department
     * grant holding every permission, and an all-departments grant without {@code AUDIT_READ}), the service's own
     * global-permission check comes before the query is parsed: every form of the removed page number gives the
     * access refusal, never the 400 field error.
     */
    @Test
    void theServiceRefusesWithoutAGlobalAuditReadBeforeThePageNumberIsRead() {
        DepartmentCatalog catalog = DepartmentCatalog.of(departmentDirectory.findAll());
        List<AccessContext> refused = List.of(
                AccessContext.forUser(
                        userId(HAEM_CHEM_HEAD),
                        List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.allOf(Permission.class))),
                        catalog),
                AccessContext.forUser(
                        userId(ADMIN),
                        List.of(AccessContext.Grant.allDepartments(
                                EnumSet.complementOf(EnumSet.of(Permission.AUDIT_READ)))),
                        catalog));
        for (AccessContext context : refused) {
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
                for (String page : OffsetPagingRejection.OBSOLETE_VALUES) {
                    assertThatThrownBy(() -> service.list(null, null, null, null, page, null))
                            .as("the removed page number, without a global AUDIT_READ")
                            .isInstanceOf(AccessDeniedException.class);
                }
            }
        }
    }

    /**
     * Cursors at the extreme times reach PostgreSQL and are answered: newest first, the rows after the latest time and
     * the rows before the earliest time are the window's rows; after the earliest and before the latest, none.
     */
    @Test
    void cursorsAtTheEarliestAndTheLatestTimeAreAnsweredWithAFullOrAnEmptyPage() throws Exception {
        LocalDate day = nextDay();
        for (int i = 0; i < 3; i++) {
            insertKeyed(at(day, 8 + i), HAEM_CHEM_ENTRY, "RESULT_RECORDED", HAEM_CHEM, "EDGE_" + i);
        }
        String range = "from=" + day + "&to=" + day;
        Instant earliest = Instant.parse("0001-01-01T00:00:00Z");
        Instant latest = Instant.parse("9999-12-31T23:59:59.999999999Z");
        List<String> all = List.of("EDGE_2", "EDGE_1", "EDGE_0");
        Map<KeysetCursor, List<String>> expected = new java.util.LinkedHashMap<>();
        expected.put(KeysetCursor.after(latest, new UUID(-1, -1)), all);
        expected.put(KeysetCursor.before(earliest, new UUID(0, 0)), all);
        expected.put(KeysetCursor.after(earliest, new UUID(0, 0)), List.of());
        expected.put(KeysetCursor.before(latest, new UUID(-1, -1)), List.of());

        for (Map.Entry<KeysetCursor, List<String>> entry : expected.entrySet()) {
            JsonNode page =
                    ok(ADMIN, AUDIT + "?" + range + "&cursor=" + entry.getKey().encode());

            assertThat(types(page)).as(entry.getKey().toString()).isEqualTo(entry.getValue());
            assertThat(page.get("nextCursor").isNull()).isTrue();
            assertThat(page.get("previousCursor").isNull()).isTrue();
            assertThat(total(page)).isEqualTo(3);
            assertNoOffsetFields(page);
        }
    }

    @Test
    void aMalformedCursorOrACursorWithAPageIsAFieldErrorThatEchoesNothing() throws Exception {
        String forged = "P-7F3K9Q";
        String cursor = KeysetCursor.after(at(nextDay(), 9), UUID.randomUUID()).encode();
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            MvcResult malformed = getAs(reader, AUDIT + "?cursor=" + forged);
            MvcResult withPage = getAs(reader, AUDIT + "?" + OffsetPagingRejection.FIRST_PAGE + "&cursor=" + cursor);

            assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
            assertThat(malformed.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(malformed).get("errors")).singleElement().satisfies(error -> {
                assertThat(error.get("field").asString()).isEqualTo(KeysetCursor.FIELD);
                assertThat(error.get("message").asString()).isEqualTo(KeysetCursor.INVALID_MESSAGE);
            });
            assertThat(malformed.getResponse().getContentAsString()).doesNotContain(forged);
            assertThat(withPage.getResponse().getStatus()).isEqualTo(400);
            // M1.19: the page number is refused as removed (it was refused as "not together with cursor" before).
            assertThat(json(withPage).get("errors")).singleElement().satisfies(error -> {
                assertThat(error.get("field").asString()).isEqualTo(OffsetPagingRejection.PARAMETER);
                assertThat(error.get("message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
            });
            assertThat(withPage.getResponse().getContentAsString()).doesNotContain(cursor);
        }
    }

    /**
     * M1-U5 review round 1, finding 1 (Codex): one precision for a cursor's time. A cursor may carry nanoseconds (a
     * forged one); the list reads its time at the database's precision, truncated once to the microsecond, and uses
     * that one instant for the keyset key and for the redundant time bound, in both directions. Before, the key kept
     * the nanoseconds (which the JDBC driver rounds) while the bound was truncated, so a fraction at or above half a
     * microsecond moved the position one microsecond on in one comparison only: rows were lost or added at the
     * boundary.
     *
     * <p>Twelve rows at three adjacent microseconds ({@code .123456}, {@code .123457}, {@code .123458}), four ids at
     * each, two below and two above the cursor's id; forged cursors at {@code .123456} and {@code .123457} plus 100,
     * 500, 789 and 999 nanoseconds, after and before. Each page is exactly the rows beyond the truncated position, and
     * the two pages of one position together are every row once, in order.
     */
    @Test
    void aCursorTimeFinerThanAMicrosecondIsReadAtTheMicrosecondInBothDirections() throws Exception {
        LocalDate day = nextDay();
        Instant base = at(day, 10).plusNanos(123_456_000);
        UUID cursorId = new UUID(0x40L << 56, 0L);
        for (int micro = 0; micro < 3; micro++) {
            for (int k = 0; k < 4; k++) {
                // Leading byte 0x10, 0x30 (below the cursor's 0x40) or 0x50, 0x70 (above), as PostgreSQL orders uuids.
                UUID id = new UUID(
                        ((0x10L + 0x20L * k) << 56) | micro, UUID.randomUUID().getLeastSignificantBits());
                insertWithId(id, base.plusNanos(1_000L * micro), "PREC_" + micro + "_" + k);
            }
        }
        String query = "from=" + day + "&to=" + day;
        List<String> all = expectedTypes(day, null, null, null, Integer.MAX_VALUE);
        assertThat(all).hasSize(12);

        // Every case is checked and every failing one reported.
        SoftAssertions softly = new SoftAssertions();
        for (int micro = 0; micro < 2; micro++) {
            for (int nanos : List.of(100, 500, 789, 999)) {
                Instant forged = base.plusNanos(1_000L * micro + nanos);
                Instant truncated = forged.truncatedTo(ChronoUnit.MICROS);
                List<String> expectedAfter =
                        expectedTypes(day, null, null, KeysetCursor.after(truncated, cursorId), Integer.MAX_VALUE);
                List<String> expectedBefore =
                        expectedTypes(day, null, null, KeysetCursor.before(truncated, cursorId), Integer.MAX_VALUE);
                // By hand: after .123456 lie the two rows there with smaller ids; after .123457 also the four at
                // .123456.
                assertThat(expectedAfter).hasSize(micro == 0 ? 2 : 6);

                JsonNode after = ok(
                        ADMIN,
                        AUDIT + "?" + query + "&cursor="
                                + KeysetCursor.after(forged, cursorId).encode());
                JsonNode before = ok(
                        ADMIN,
                        AUDIT + "?" + query + "&cursor="
                                + KeysetCursor.before(forged, cursorId).encode());

                softly.assertThat(types(after)).as("after %s", forged).isEqualTo(expectedAfter);
                softly.assertThat(types(before)).as("before %s", forged).isEqualTo(expectedBefore);
                List<String> together = new ArrayList<>(types(before));
                together.addAll(types(after));
                softly.assertThat(together)
                        .as("no row skipped or repeated at %s", forged)
                        .isEqualTo(all);
                softly.assertThat(after.get("nextCursor").isNull())
                        .as("no next after %s", forged)
                        .isTrue();
                softly.assertThat(before.get("previousCursor").isNull())
                        .as("no previous before %s", forged)
                        .isTrue();
                // The cursors the pages give continue them exactly.
                boolean previous = !after.get("previousCursor").isNull();
                boolean next = !before.get("nextCursor").isNull();
                softly.assertThat(previous)
                        .as("a previous cursor after %s", forged)
                        .isTrue();
                softly.assertThat(next).as("a next cursor before %s", forged).isTrue();
                if (previous) {
                    softly.assertThat(types(ok(
                                    ADMIN,
                                    AUDIT + "?" + query + "&cursor="
                                            + after.get("previousCursor").asString())))
                            .as("back from the page after %s", forged)
                            .isEqualTo(expectedBefore);
                }
                if (next) {
                    softly.assertThat(types(ok(
                                    ADMIN,
                                    AUDIT + "?" + query + "&cursor="
                                            + before.get("nextCursor").asString())))
                            .as("on from the page before %s", forged)
                            .isEqualTo(expectedAfter);
                }
            }
        }
        softly.assertAll();
    }

    /**
     * M1-U5 privacy review, note 1: a cursor carries the audit row's own id (a key generated for the audit row), never
     * the id of the record the action concerned, the event id or the actor's id. Checked on the next cursor of a first
     * page and the previous cursor of the second, against the boundary rows read back from the database.
     */
    @Test
    void aCursorCarriesTheAuditRowsOwnIdNeverTheEntityEventOrActorId() throws Exception {
        LocalDate day = nextDay();
        for (int i = 0; i < 51; i++) {
            insert(at(day, 1).plusSeconds(60L * i), SEROLOGY_ENTRY, "RESULT_RECORDED", "IDS_" + i, SEROLOGY, "{}");
        }
        String query = "from=" + day + "&to=" + day;
        JsonNode first = ok(ADMIN, AUDIT + "?" + query);
        assertThat(types(first)).hasSize(50).endsWith("IDS_1");
        JsonNode second = ok(
                ADMIN,
                AUDIT + "?" + query + "&cursor=" + first.get("nextCursor").asString());
        assertThat(types(second)).containsExactly("IDS_0");

        Map<String, KeysetCursor> boundaries = Map.of(
                "IDS_1", KeysetCursor.decode(first.get("nextCursor").asString()),
                "IDS_0", KeysetCursor.decode(second.get("previousCursor").asString()));
        boundaries.forEach((type, cursor) -> {
            Map<String, Object> row = jdbc.sql("""
                            SELECT id, entity_id, event_id, actor_id, occurred_at FROM audit_event
                             WHERE entity_type = :type AND occurred_at >= :from AND occurred_at < :to
                            """)
                    .param("type", type)
                    .param("from", day.atStartOfDay(GUYANA).toOffsetDateTime())
                    .param("to", day.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                    .query()
                    .singleRow();
            assertThat(cursor.id()).as(type).isEqualTo(row.get("id"));
            assertThat(cursor.id())
                    .as("%s: never the entity, event or actor id", type)
                    .isNotEqualTo(row.get("entity_id"))
                    .isNotEqualTo(row.get("event_id"))
                    .isNotEqualTo(row.get("actor_id"));
            assertThat(row.get("entity_id")).isNotNull();
            assertThat(row.get("actor_id")).isNotNull();
        });
    }

    // ---- sealed departments (main-application plan M3.7, section 5a (e), erratum F2) ----
    //
    // A sealed fixture department of this class's own database, created by the first test that needs it. From then on
    // every page of this class without a department filter carries the visible-department predicate over it; the S3.5
    // and M1.12 tests above select their own days, which hold no sealed row.

    static final UUID SEALED = UUID.fromString("01900000-0000-7000-8000-0000000001f8");
    static final String SEALED_CODE = "sealed-audit-fixture";
    static final String SEALED_HEAD = "sealed.audit.head";
    static final String SEALED_MIXED = "sealed.audit.mixed";

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("id"));

    /**
     * For the Admin and the Director alike: the sealed department's rows are not listed and not counted (with and
     * without an action filter), the department is not offered for the filter, and its code is refused exactly as a
     * code that does not exist. Positive control: its rows are in the table, and the restricted (unsealed) department's
     * row and the row of no department are listed.
     */
    @Test
    void theSealedDepartmentsRowsAreNeitherListedNorCountedNorNamedForEitherReader() throws Exception {
        sealedFixture();
        LocalDate day = nextDay();
        insert(at(day, 9), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(at(day, 10), SEALED_HEAD, "RESULT_RECORDED", "RESULT", SEALED, "{}");
        insert(at(day, 11), SEALED_HEAD, "EXPORT_CREATED", "EXPORT", SEALED, "{}");
        insert(at(day, 12), null, "QC_RUN_REOPENED", "QC_RUN", null, "{}");
        insert(at(day, 13), RESTRICTED_ENTRY, "RESULT_RECORDED", "RESULT", RESTRICTED, "{}");
        String range = "from=" + day + "&to=" + day;
        assertThat(rowsOfDepartment(SEALED, day))
                .as("positive control: the sealed rows are in the table")
                .isEqualTo(2);

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?" + range);
            assertThat(total(page)).as(reader).isEqualTo(3);
            assertThat(departmentsOf(page)).as(reader).containsExactly(RESTRICTED_CODE, "none", "haem-chem");
            assertThat(offered(page))
                    .as("%s: offered for the filter", reader)
                    .contains("haem-chem", "serology", RESTRICTED_CODE)
                    .doesNotContain(SEALED_CODE);
            assertThat(page.toString()).doesNotContain(SEALED_CODE).doesNotContain(SEALED_HEAD);

            assertThat(total(ok(reader, AUDIT + "?action=RESULT_RECORDED&" + range)))
                    .isEqualTo(2);
            JsonNode exports = ok(reader, AUDIT + "?action=EXPORT_CREATED&" + range);
            assertThat(total(exports)).isZero();
            assertThat(items(exports)).isEmpty();

            MvcResult sealed = getAs(reader, AUDIT + "?department=" + SEALED_CODE + "&" + range);
            MvcResult unknown = getAs(reader, AUDIT + "?department=no-such-department&" + range);
            assertThat(sealed.getResponse().getStatus()).isEqualTo(400);
            assertThat(withoutInstance(sealed))
                    .as("%s: the sealed code is refused as an unknown one", reader)
                    .isEqualTo(withoutInstance(unknown));
            assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SEALED_CODE);
        }
    }

    /**
     * Main-application plan M3.4b (D324): a holder of the quality assurance role (an all-departments grant of
     * {@code AUDIT_READ} and {@code USER_ADMIN}) is the third reader and reads exactly the Admin's page on the same
     * filter: the same rows, {@code totalItems}, offered departments and both cursors, on the first page and on the
     * page its {@code nextCursor} leads to. The sealed fixture's rows, and the row of no department whose actor is the
     * lab head granted only there, are left out for it as for the Admin (counted: 55 visible of 58).
     */
    @Test
    void aQualityAssuranceHolderReadsTheAdminsPageWithTheSealedRowsLeftOutAsForTheAdmin() throws Exception {
        sealedFixture();
        String holder = "qa.audit.holder";
        user(holder, "QUALITY_ASSURANCE", null);
        identityLookup.evictAll();
        LocalDate day = nextDay();
        Instant newest = at(day, 22);
        for (int i = 0; i < 55; i++) {
            insertKeyed(newest.minusSeconds(60L * i), HAEM_CHEM_ENTRY, "RESULT_RECORDED", HAEM_CHEM, "QA_" + i);
        }
        insertKeyed(newest.plusSeconds(30), SEALED_HEAD, "RESULT_RECORDED", SEALED, "QA_HIDDEN_0");
        insertKeyed(newest.minusSeconds(60L * 20 + 30), SEALED_HEAD, "RESULT_RECORDED", SEALED, "QA_HIDDEN_1");
        insertKeyed(newest.minusSeconds(60L * 50 + 30), SEALED_HEAD, "RESULT_RECORDED", null, "QA_HIDDEN_2");
        String range = "from=" + day + "&to=" + day;

        JsonNode adminFirst = ok(ADMIN, AUDIT + "?" + range);
        JsonNode holderFirst = ok(holder, AUDIT + "?" + range);
        assertThat(total(adminFirst))
                .as("positive control: three rows are hidden from the Admin")
                .isEqualTo(55);
        assertThat(items(adminFirst)).hasSize(50);
        assertThat(cursorOf(adminFirst, "nextCursor").isNull()).isFalse();
        assertThat(holderFirst).as("the first page, whole").isEqualTo(adminFirst);
        assertThat(holderFirst.toString()).doesNotContain(SEALED_CODE).doesNotContain(SEALED_HEAD);

        String next =
                AUDIT + "?" + range + "&cursor=" + adminFirst.get("nextCursor").asString();
        JsonNode adminSecond = ok(ADMIN, next);
        JsonNode holderSecond = ok(holder, next);
        assertThat(items(adminSecond)).hasSize(5);
        assertThat(cursorOf(adminSecond, "previousCursor").isNull()).isFalse();
        assertThat(holderSecond).as("the page after the first, whole").isEqualTo(adminSecond);
    }

    /**
     * A cursor page never stops on a hidden row (erratum F2's walk). Newest first the day holds 5 hidden rows, 50
     * visible, 30 hidden, 50 visible, 10 hidden, 30 visible and 20 hidden; every other visible row has no department.
     * For both readers: the forward walk gives pages of 50, 50 and 30 and no fourth, empty page; the backward walk from
     * the last page gives 30, 50 and 50 in walk order (50, 50 and 30 once its pages are put first page first); each,
     * concatenated in display order, equals the repository's offset listing of the same filter exactly (same rows, same
     * order, no duplicate, no gap); {@code totalItems} is 130 on every page; the same pair of walks with the action
     * filter ({@code RESULT_RECORDED}: the department rows only) equals the action listing; and no cursor names a hidden
     * row. The hidden rows are of two kinds, alternately (unit M3-U3, review 1, finding 1): the sealed department's
     * rows, and rows of no department whose actor is the lab head granted only there (withheld from both readers), all
     * {@code RESULT_RECORDED}, so the walks with and without the action filter, their keyset reads both ways, their
     * totals and the "is there a page beyond" reads all meet both kinds.
     */
    @Test
    void aCursorPageNeverStopsOnAHiddenRow() throws Exception {
        sealedFixture();
        LocalDate day = nextDay();
        Instant newest = at(day, 23);
        List<String> visible = new ArrayList<>();
        List<String> visibleResults = new ArrayList<>();
        Set<UUID> hiddenIds = new HashSet<>();
        int position = 0;
        int hiddenCount = 0;
        int[][] runs = {{5, 0}, {50, 1}, {30, 0}, {50, 1}, {10, 0}, {30, 1}, {20, 0}}; // {rows, visible?}
        for (int[] run : runs) {
            for (int i = 0; i < run[0]; i++) {
                Instant time = newest.minusSeconds(60L * position++);
                if (run[1] == 0) {
                    // Alternately a sealed department's row and a withheld actor's row of no department.
                    UUID hiddenDepartment = hiddenCount % 2 == 0 ? SEALED : null;
                    hiddenIds.add(
                            insertKeyed(time, SEALED_HEAD, "RESULT_RECORDED", hiddenDepartment, "H_" + hiddenCount++));
                } else {
                    int index = visible.size();
                    String type = "V_" + index;
                    if (index % 2 == 0) {
                        insertKeyed(time, HAEM_CHEM_ENTRY, "RESULT_RECORDED", HAEM_CHEM, type);
                        visibleResults.add(type);
                    } else {
                        insertKeyed(time, null, "QC_RUN_REOPENED", null, type);
                    }
                    visible.add(type);
                }
            }
        }
        assertThat(visible).hasSize(130);
        assertThat(visibleResults).hasSize(65);
        assertThat(hiddenIds).hasSize(65);
        String query = "from=" + day + "&to=" + day;
        Instant from = day.atStartOfDay(GUYANA).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(GUYANA).toInstant();

        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's rows of no department are in the table")
                .isEqualTo(32);
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            Set<UUID> visibleDepartments =
                    AuditEventService.visibleDepartments(accessContextOf(reader).catalogDepartmentsNotSealed());
            assertThat(visibleDepartments).as("the listing's departments").doesNotContain(SEALED);
            Set<UUID> withheld = AuditEventService.withheldActors(withheldUsersFor(reader));
            assertThat(withheld).as("the listing's withheld actors").contains(userId(SEALED_HEAD));
            PageRequest all = PageRequest.of(0, 1000, NEWEST_FIRST);
            List<String> listing = listingTypes(events.findPage(from, to, visibleDepartments, withheld, all));
            List<String> actionListing = listingTypes(
                    events.findPageWithAction("RESULT_RECORDED", from, to, visibleDepartments, withheld, all));
            assertThat(listing).as("the repository's listing, %s", reader).isEqualTo(visible);
            assertThat(actionListing).isEqualTo(visibleResults);

            List<JsonNode> forward = walkForward(reader, query);
            assertThat(forward)
                    .as("%s: three pages, no empty fourth one", reader)
                    .extracting(page -> page.get("items").size())
                    .containsExactly(50, 50, 30);
            assertThat(allTypes(forward)).as("forward, %s", reader).isEqualTo(listing);
            assertEnds(forward);
            List<JsonNode> backward = walkBackward(reader, query, forward.getLast());
            assertThat(backward)
                    .as("%s: walked 30, 50, 50; first page first", reader)
                    .extracting(page -> page.get("items").size())
                    .containsExactly(50, 50, 30);
            assertThat(allTypes(backward)).as("backward, %s", reader).isEqualTo(listing);
            assertEnds(backward);
            for (JsonNode page : concat(forward, backward)) {
                assertThat(total(page))
                        .as("%s: the total on every page", reader)
                        .isEqualTo(130);
            }

            List<JsonNode> results = walkForward(reader, "action=RESULT_RECORDED&" + query);
            assertThat(results).extracting(page -> page.get("items").size()).containsExactly(50, 15);
            assertThat(allTypes(results)).isEqualTo(actionListing);
            assertEnds(results);
            List<JsonNode> resultsBack = walkBackward(reader, "action=RESULT_RECORDED&" + query, results.getLast());
            assertThat(resultsBack).extracting(page -> page.get("items").size()).containsExactly(50, 15);
            assertThat(allTypes(resultsBack)).isEqualTo(actionListing);
            assertEnds(resultsBack);
            for (JsonNode page : concat(results, resultsBack)) {
                assertThat(total(page)).isEqualTo(65);
            }

            for (JsonNode page : concat(concat(forward, backward), concat(results, resultsBack))) {
                for (String field : List.of("nextCursor", "previousCursor")) {
                    if (!page.get(field).isNull()) {
                        assertThat(hiddenIds)
                                .as("%s names a visible row", field)
                                .doesNotContain(
                                        KeysetCursor.decode(page.get(field).asString())
                                                .id());
                    }
                }
            }
        }
    }

    /**
     * A user granted only in the sealed department is never named: the login lookup leaves the login out, and the
     * withheld users are exactly the logins it leaves out (the sealed-only head; not the head who also holds a grant
     * outside, not a seeded user, never an all-departments reader). Unit M3-U3, review 1, finding 1: an audit row of no
     * department whose actor is that user is no longer listed or counted at all (M3.7a listed it as {@code WITHHELD});
     * {@code WITHHELD} stays reachable on a row that carries a visible department, here one the user wrote in Haem/Chem
     * (as if before the grants moved to the sealed department): no login and no id. A user who also holds a grant
     * outside keeps the login ({@code USER}), and a row with no actor is {@code SYSTEM} (the controls).
     */
    @Test
    void aUserGrantedOnlyInASealedDepartmentIsNeverNamed() throws Exception {
        sealedFixture();
        UUID sealedOnly = userId(SEALED_HEAD);
        UUID mixed = userId(SEALED_MIXED);
        UUID entry = userId(HAEM_CHEM_ENTRY);
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(reader))) {
                assertThat(logins.loginsOf(List.of(sealedOnly, mixed, entry)))
                        .as(reader)
                        .containsOnly(Map.entry(mixed, SEALED_MIXED), Map.entry(entry, HAEM_CHEM_ENTRY));
            }
            assertThat(withheldUsersFor(reader))
                    .as("%s: the withheld users are the logins left out", reader)
                    .contains(sealedOnly)
                    .doesNotContain(mixed, entry, userId(ADMIN), userId(DIRECTOR));
        }

        LocalDate day = nextDay();
        insert(at(day, 8), null, "SEED_LOADED", "SEED_BATCH", null, "{}");
        insert(at(day, 9), SEALED_HEAD, "QC_RUN_REOPENED", "QC_RUN", null, "{}");
        insert(at(day, 10), SEALED_MIXED, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        insert(at(day, 11), SEALED_HEAD, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's row of no department is in the table")
                .isOne();
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?from=" + day + "&to=" + day);
            List<JsonNode> items = items(page);
            assertThat(items).hasSize(3);
            assertThat(total(page))
                    .as("%s: the row of no department is not counted", reader)
                    .isEqualTo(3);
            assertRow(items.get(0), at(day, 11), null, "WITHHELD", "RESULT_RECORDED", "RESULT", "haem-chem", null);
            assertRow(items.get(1), at(day, 10), SEALED_MIXED, "USER", "RESULT_RECORDED", "RESULT", "haem-chem", null);
            assertRow(items.get(2), at(day, 8), null, "SYSTEM", "SEED_LOADED", "SEED_BATCH", null, null);
            assertThat(total(ok(reader, AUDIT + "?action=QC_RUN_REOPENED&from=" + day + "&to=" + day)))
                    .as("%s: nor under its action", reader)
                    .isZero();
            assertThat(page.toString()).doesNotContain(SEALED_HEAD).doesNotContain(sealedOnly.toString());
        }
    }

    /**
     * Unit M3-U3, review 1, finding 1, on a real read-audit row (not an inserted one): the lab head granted only in the
     * sealed department looks up an accession number no sample has, which writes a {@code SAMPLE_LOOKED_UP} row with
     * {@code found: false}, the head as actor and no department. For the Admin and the Director alike that row is not
     * listed and not counted: 50 visible lookup rows of no department just after it and 30 just before it put a page
     * boundary exactly around it, and the forward and the backward walks (action filter {@code SAMPLE_LOOKED_UP}, the
     * day) show every visible row once, in order, neither the hidden row nor a gap, with the same total on every page,
     * and no cursor names it; the walk without the action filter does not show it either, and no row is
     * {@code WITHHELD}; the department filter does not surface it (Haem/Chem lists no refused lookup; the sealed code is
     * refused as an unknown one). Positive control: the same refused lookup by an unsealed department's lab head is
     * listed, with the login, and counted.
     */
    @Test
    void aSealedOnlyLabHeadsRefusedLookupIsNeitherListedNorCounted() throws Exception {
        sealedFixture();
        UUID sealedOnly = userId(SEALED_HEAD);
        LocalDate today = LocalDate.now(GUYANA);
        String day = "from=" + today + "&to=" + today;
        String lookups = "action=SAMPLE_LOOKED_UP&" + day;
        long refusalsBefore = lookupRefusalsBy(SEALED_HEAD);

        assertThat(lookup(SEALED_HEAD, UNKNOWN_ACCESSION).getResponse().getStatus())
                .as("the refused lookup")
                .isEqualTo(404);
        assertThat(lookupRefusalsBy(SEALED_HEAD) - refusalsBefore)
                .as("positive control: the read audit wrote the refusal row (no record, no department)")
                .isOne();
        UUID hidden = jdbc.sql("""
                        SELECT id FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_LOOKED_UP' AND department_id IS NULL
                         ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).param("actor", sealedOnly).query(UUID.class).single();
        Instant hiddenAt = occurredAt(hidden);
        for (int i = 1; i <= 50; i++) {
            insertKeyed(hiddenAt.plus(i, ChronoUnit.MICROS), HAEM_CHEM_HEAD, "SAMPLE_LOOKED_UP", null, "NEWER_" + i);
        }
        for (int i = 1; i <= 30; i++) {
            insertKeyed(hiddenAt.minus(i, ChronoUnit.MICROS), HAEM_CHEM_HEAD, "SAMPLE_LOOKED_UP", null, "OLDER_" + i);
        }
        List<Instant> expected = jdbc
                .sql("""
                        SELECT occurred_at FROM audit_event
                         WHERE action = 'SAMPLE_LOOKED_UP' AND occurred_at >= :from AND occurred_at < :to
                           AND id <> :hidden
                         ORDER BY occurred_at DESC, id DESC
                        """)
                .param("from", today.atStartOfDay(GUYANA).toOffsetDateTime())
                .param("to", today.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                .param("hidden", hidden)
                .query(java.time.OffsetDateTime.class)
                .list()
                .stream()
                .map(java.time.OffsetDateTime::toInstant)
                .toList();
        assertThat(expected).as("every lookup of the day but the hidden one").hasSizeGreaterThanOrEqualTo(80);

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            List<JsonNode> forward = walkForward(reader, lookups);
            assertThat(forward.size()).as("%s: at least two pages", reader).isGreaterThanOrEqualTo(2);
            assertThat(items(forward.getFirst()))
                    .as("%s: the first page", reader)
                    .hasSize(50);
            assertThat(times(forward.getFirst()).getLast())
                    .as("%s: the first page ends just after the hidden row", reader)
                    .isEqualTo(hiddenAt.plus(1, ChronoUnit.MICROS));
            assertThat(times(forward.get(1)).getFirst())
                    .as("%s: the second page starts just before it", reader)
                    .isEqualTo(hiddenAt.minus(1, ChronoUnit.MICROS));
            assertThat(allTimes(forward)).as("forward, %s", reader).isEqualTo(expected);
            assertEnds(forward);
            List<JsonNode> backward = walkBackward(reader, lookups, forward.getLast());
            assertThat(allTimes(backward)).as("backward, %s", reader).isEqualTo(expected);
            assertEnds(backward);
            for (JsonNode page : concat(forward, backward)) {
                assertThat(total(page))
                        .as("%s: the total on every page", reader)
                        .isEqualTo(expected.size());
                for (String field : List.of("nextCursor", "previousCursor")) {
                    if (!page.get(field).isNull()) {
                        assertThat(KeysetCursor.decode(page.get(field).asString())
                                        .id())
                                .as("%s names a visible row", field)
                                .isNotEqualTo(hidden);
                    }
                }
                assertThat(items(page))
                        .extracting(row -> row.get("actorKind").asString())
                        .doesNotContain("WITHHELD");
            }

            List<JsonNode> everything = walkForward(reader, day);
            assertThat(allTimes(everything))
                    .as("%s: without the action filter", reader)
                    .doesNotContain(hiddenAt);
            for (JsonNode page : everything) {
                assertThat(items(page))
                        .extracting(row -> row.get("actorKind").asString())
                        .doesNotContain("WITHHELD");
            }

            JsonNode haemChem = ok(reader, AUDIT + "?department=haem-chem&" + lookups);
            assertThat(times(haemChem)).as("%s: the department filter", reader).doesNotContain(hiddenAt);
            MvcResult sealed = getAs(reader, AUDIT + "?department=" + SEALED_CODE + "&" + lookups);
            MvcResult unknown = getAs(reader, AUDIT + "?department=no-such-department&" + lookups);
            assertThat(sealed.getResponse().getStatus()).isEqualTo(400);
            assertThat(withoutInstance(sealed)).isEqualTo(withoutInstance(unknown));
        }

        // The positive control: an unsealed department's lab head, the same refused lookup, is listed and counted.
        long totalBefore = total(ok(ADMIN, AUDIT + "?" + lookups));
        assertThat(lookup(HAEM_CHEM_HEAD, UNKNOWN_ACCESSION).getResponse().getStatus())
                .isEqualTo(404);
        UUID control = jdbc.sql("""
                        SELECT id FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_LOOKED_UP' AND entity_id IS NULL
                         ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """)
                .param("actor", userId(HAEM_CHEM_HEAD))
                .query(UUID.class)
                .single();
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?" + lookups);
            assertThat(total(page)).as("%s: counted", reader).isEqualTo(totalBefore + 1);
            assertRow(
                    items(page).getFirst(),
                    occurredAt(control),
                    HAEM_CHEM_HEAD,
                    "USER",
                    "SAMPLE_LOOKED_UP",
                    "SAMPLE",
                    null,
                    null);
        }
    }

    /**
     * Main-application plan M3.10 with unit M3-U3's review-1 fix (its finding 1), on the session store's real audit
     * rows: the events {@code SessionStarted}, {@code SessionEnded} and {@code SessionReaped} published in a transaction
     * and written by the real {@code AuditLog} listeners (section 5a (g): entity {@code USER_SESSION}, no department).
     * The plan's F3 (Errata 1) expected exactly these rows from M3.10 on: a {@code SIGNED_IN} or {@code SIGNED_OUT} row
     * of the lab head granted only in the sealed department has no department, so it is neither listed nor counted for
     * the Admin or the Director, under the action filter either. The reaper's end of that head's session has no actor
     * (a system event, Amendment 27 (h)), but its time would still tell when the hidden person worked, so it is neither
     * listed nor counted either (unit M3-U4, review 1, privacy finding 1; decision D329): it is found through its
     * session's {@code SIGNED_IN} row, which names the withheld head. Positive controls: the hidden reaped end is in the
     * table; an unsealed department's lab head's sign-ins are listed with the login ({@code USER}) and counted, and the
     * reaper's end of that head's session on the same day is listed as {@code SYSTEM}, naming no one, and counted. No
     * reader of the sealed department reads this page: the audit page needs {@code AUDIT_READ} through an
     * all-departments grant, which no department grant gives, so the sealed head itself is refused the page (403) as
     * before.
     */
    @Test
    void aSealedOnlyUsersSessionRowsAndTheReapersEndOfThemAreNeitherListedNorCounted() throws Exception {
        sealedFixture();
        LocalDate day = nextDay();
        UUID sealedOnly = userId(SEALED_HEAD);
        UUID haemChemHead = userId(HAEM_CHEM_HEAD);
        UUID hidden = UUID.randomUUID();
        UUID visible = UUID.randomUUID();
        UUID reaped = UUID.randomUUID();
        UUID visibleReaped = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publishEvent(
                    new SessionStarted(UUID.randomUUID(), hidden, sealedOnly, SessionMethod.LOCAL, at(day, 9)));
            publisher.publishEvent(
                    new SessionEnded(UUID.randomUUID(), hidden, sealedOnly, SessionEndReason.SIGNED_OUT, at(day, 10)));
            publisher.publishEvent(
                    new SessionStarted(UUID.randomUUID(), visible, haemChemHead, SessionMethod.LOCAL, at(day, 11)));
            publisher.publishEvent(
                    new SessionStarted(UUID.randomUUID(), reaped, sealedOnly, SessionMethod.LOCAL, at(day, 8)));
            publisher.publishEvent(
                    new SessionReaped(UUID.randomUUID(), reaped, sealedOnly, SessionEndReason.IDLE, at(day, 12)));
            publisher.publishEvent(new SessionStarted(
                    UUID.randomUUID(), visibleReaped, haemChemHead, SessionMethod.LOCAL, at(day, 7)));
            publisher.publishEvent(new SessionReaped(
                    UUID.randomUUID(), visibleReaped, haemChemHead, SessionEndReason.IDLE, at(day, 13)));
        });
        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's three session rows of no department are in the table")
                .isEqualTo(3);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE entity_type = 'USER_SESSION' AND entity_id = :id AND action = 'SIGNED_OUT'
                           AND actor_id IS NULL AND department_id IS NULL AND diff ->> 'source' = 'session-reaper'
                        """).param("id", reaped).query(Long.class).single())
                .as("positive control: the hidden reaped end is in the table, with no actor and no department")
                .isOne();
        String range = "from=" + day + "&to=" + day;

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?" + range);
            assertThat(total(page))
                    .as(
                            "%s: the sealed-only head's rows, its reaped end included, are neither listed nor counted",
                            reader)
                    .isEqualTo(3);
            List<JsonNode> items = items(page);
            assertThat(items).hasSize(3);
            assertRow(items.get(0), at(day, 13), null, "SYSTEM", "SIGNED_OUT", "USER_SESSION", null, null);
            assertRow(items.get(1), at(day, 11), HAEM_CHEM_HEAD, "USER", "SIGNED_IN", "USER_SESSION", null, null);
            assertRow(items.get(2), at(day, 7), HAEM_CHEM_HEAD, "USER", "SIGNED_IN", "USER_SESSION", null, null);
            assertThat(times(page))
                    .as("%s: no row at the hidden end's time", reader)
                    .doesNotContain(at(day, 12));
            assertThat(total(ok(reader, AUDIT + "?action=SIGNED_IN&" + range)))
                    .as("%s: nor under its action", reader)
                    .isEqualTo(2);
            JsonNode signedOut = ok(reader, AUDIT + "?action=SIGNED_OUT&" + range);
            assertThat(total(signedOut))
                    .as("%s: only the visible user's reaped end", reader)
                    .isEqualTo(1);
            assertThat(times(signedOut)).containsExactly(at(day, 13));
            assertThat(page.toString()).doesNotContain(SEALED_HEAD).doesNotContain(sealedOnly.toString());
            assertThat(items).extracting(row -> row.get("actorKind").asString()).doesNotContain("WITHHELD");
        }
        assertThat(getAs(SEALED_HEAD, AUDIT + "?" + range).getResponse().getStatus())
                .as("the sealed department's own head does not read the audit page")
                .isEqualTo(403);
    }

    /**
     * Main-application plan M3.11b, with unit M3-U4's privacy review (round 1, duty "audit failed sign-ins later"; register
     * item 152 (e)): a refused sign-in has no department, like a session row, so D325's treatment must reach it. It names
     * its account as actor (the actor rule: a person's event), so D325's actor condition already ties it to the person
     * without naming anyone: a sealed-only head's refusal is in the table but neither listed nor counted, under the
     * action filter too; a visible user's refusal on the same day is listed under that user (the control).
     */
    @Test
    void aSealedOnlyUsersRefusedSignInIsNeitherListedNorCounted() throws Exception {
        sealedFixture();
        LocalDate day = nextDay();
        UUID sealedOnly = userId(SEALED_HEAD);
        UUID haemChemHead = userId(HAEM_CHEM_HEAD);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publishEvent(
                    new SignInRefused(UUID.randomUUID(), sealedOnly, SignInRefusalReason.WRONG_PASSWORD, at(day, 9)));
            publisher.publishEvent(new SignInRefused(
                    UUID.randomUUID(), haemChemHead, SignInRefusalReason.WRONG_PASSWORD, at(day, 10)));
        });
        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's refusal, of no department, is in the table")
                .isEqualTo(1);
        String range = "from=" + day + "&to=" + day;

        for (String reader : List.of(ADMIN, DIRECTOR)) {
            JsonNode page = ok(reader, AUDIT + "?" + range);
            assertThat(total(page))
                    .as("%s: only the visible user's refusal", reader)
                    .isEqualTo(1);
            assertRow(
                    items(page).get(0),
                    at(day, 10),
                    HAEM_CHEM_HEAD,
                    "USER",
                    "SIGN_IN_REFUSED",
                    "USER_SESSION",
                    null,
                    null);
            JsonNode refused = ok(reader, AUDIT + "?action=SIGN_IN_REFUSED&" + range);
            assertThat(total(refused)).as("%s: nor under its action", reader).isEqualTo(1);
            assertThat(times(refused)).containsExactly(at(day, 10));
            assertThat(page.toString()).doesNotContain(SEALED_HEAD).doesNotContain(sealedOnly.toString());
        }
    }

    /** An accession number no sample has (synthetic form). */
    private static final String UNKNOWN_ACCESSION = "NPHRL-991231-9999";

    /**
     * The retention job's record (main-application plan M4.16a, merged from the design branch at {@code 7290d015}) on
     * the audit page, against the withheld-actor condition of unit M3-U3, review 1, finding 1: a
     * {@code RETENTION_PURGED} row, written by the real listener with no access scope open (as the job's purge
     * publishes it), has no actor and no department. For every reader (the Admin and the Director) it is listed with
     * the actor kind {@code SYSTEM} and counted, with and without the action filter, on a day where the condition is at
     * work: the sealed-only lab head is in the reader's withheld set and that head's row of no department on the same
     * day is hidden (both positive controls). The condition keeps the purge row by its {@code actor_id IS NULL} branch.
     */
    @Test
    void aRetentionPurgedRowIsListedAsSystemForEveryReaderAndNeverLeftOutAsWithheld() throws Exception {
        sealedFixture();
        UUID sealedOnly = userId(SEALED_HEAD);
        LocalDate day = nextDay();
        Instant purgedAt = at(day, 2);
        UUID eventId = UuidV7.next();
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> publisher.publishEvent(new RetentionPurged(
                        eventId,
                        purgedAt,
                        "planted-target",
                        purgedAt.minus(7, ChronoUnit.DAYS),
                        3L,
                        RetentionSource.RETENTION)));
        insert(at(day, 3), SEALED_HEAD, "QC_RUN_REOPENED", "QC_RUN", null, "{}");

        assertThat(jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE event_id = :eventId AND action = 'RETENTION_PURGED'
                           AND actor_id IS NULL AND department_id IS NULL
                        """).param("eventId", eventId).query(Long.class).single())
                .as("positive control: the listener wrote the purge row with no actor and no department")
                .isOne();
        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's row of no department is in the table")
                .isOne();
        String range = "from=" + day + "&to=" + day;
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            assertThat(withheldUsersFor(reader))
                    .as("%s: positive control: the withheld-actor condition is at work", reader)
                    .contains(sealedOnly);
            JsonNode page = ok(reader, AUDIT + "?" + range);
            assertThat(items(page))
                    .as("%s: the purge row only (the withheld actor's row is hidden)", reader)
                    .hasSize(1);
            assertThat(total(page)).as("%s: counted", reader).isOne();
            assertRow(items(page).getFirst(), purgedAt, null, "SYSTEM", "RETENTION_PURGED", "RETENTION", null, null);
            JsonNode filtered = ok(reader, AUDIT + "?action=RETENTION_PURGED&" + range);
            assertThat(items(filtered)).as("%s: under its action", reader).hasSize(1);
            assertThat(total(filtered))
                    .as("%s: counted under its action", reader)
                    .isOne();
            assertRow(
                    items(filtered).getFirst(), purgedAt, null, "SYSTEM", "RETENTION_PURGED", "RETENTION", null, null);
        }
    }

    /**
     * A reference release's audit row (main-application plan, stage 6, M6.1; merged from the design branch at
     * {@code 4fffd575}) against the withheld-actor condition of unit M3-U3, review 1, finding 1: the row the
     * configuration load writes (no actor, no department; inserted here with exactly those columns, which
     * {@code ReferenceReleaseLoaderIT}'s first case pins for the real loader) is listed with the actor kind
     * {@code SYSTEM} and counted for the Admin and the Director, with and without the action filter, on a day where the
     * condition is at work (the sealed-only lab head withheld, that head's row of no department hidden; both positive
     * controls). The condition keeps it by its {@code actor_id IS NULL} branch, as it keeps the retention job's rows.
     */
    @Test
    void aReferenceReleaseLoadedRowIsListedAsSystemForEveryReaderAndNeverLeftOutAsWithheld() throws Exception {
        sealedFixture();
        UUID sealedOnly = userId(SEALED_HEAD);
        LocalDate day = nextDay();
        Instant loadedAt = at(day, 6);
        insert(loadedAt, null, "REFERENCE_RELEASE_LOADED", "REFERENCE_RELEASE", UUID.randomUUID(), null, """
                {"kind": "MARKERS", "release": 1, "checksum": "%s", "added": 0, "changed": 0, "retired": 0,
                 "approvedByRole": "BIOINFORMATICS_OFFICER", "approvedOn": "2026-12-21", "confirmed": false,
                 "source": "config-load"}""".formatted(
                        "0".repeat(64)));
        insert(at(day, 7), SEALED_HEAD, "QC_RUN_REOPENED", "QC_RUN", null, "{}");
        assertThat(rowsWithoutDepartmentBy(SEALED_HEAD, day))
                .as("positive control: the withheld actor's row of no department is in the table")
                .isOne();

        String range = "from=" + day + "&to=" + day;
        for (String reader : List.of(ADMIN, DIRECTOR)) {
            assertThat(withheldUsersFor(reader))
                    .as("%s: positive control: the withheld-actor condition is at work", reader)
                    .contains(sealedOnly);
            JsonNode page = ok(reader, AUDIT + "?" + range);
            assertThat(items(page))
                    .as("%s: the release row only (the withheld actor's row is hidden)", reader)
                    .hasSize(1);
            assertThat(total(page)).as("%s: counted", reader).isOne();
            assertRow(
                    items(page).getFirst(),
                    loadedAt,
                    null,
                    "SYSTEM",
                    "REFERENCE_RELEASE_LOADED",
                    "REFERENCE_RELEASE",
                    null,
                    null);
            JsonNode filtered = ok(reader, AUDIT + "?action=REFERENCE_RELEASE_LOADED&" + range);
            assertThat(items(filtered)).as("%s: under its action", reader).hasSize(1);
            assertThat(total(filtered))
                    .as("%s: counted under its action", reader)
                    .isOne();
            assertRow(
                    items(filtered).getFirst(),
                    loadedAt,
                    null,
                    "SYSTEM",
                    "REFERENCE_RELEASE_LOADED",
                    "REFERENCE_RELEASE",
                    null,
                    null);
        }
    }

    /** {@code POST /api/v1/samples/lookup} as {@code username}. */
    private MvcResult lookup(String username, String accessionNo) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                "/api/v1/samples/lookup")
                        .header(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(username))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("accessionNo", accessionNo))))
                .andReturn();
    }

    /** The user's refused lookups: rows with no record, no department and {@code found: false}. */
    private long lookupRefusalsBy(String username) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_LOOKED_UP' AND entity_id IS NULL
                           AND department_id IS NULL AND diff = '{"found": false}'::jsonb
                        """).param("actor", userId(username)).query(Long.class).single();
    }

    /** The rows of no department written by {@code username} on {@code day}. */
    private long rowsWithoutDepartmentBy(String username, LocalDate day) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE actor_id = :actor AND department_id IS NULL
                           AND occurred_at >= :from AND occurred_at < :to
                        """)
                .param("actor", userId(username))
                .param("from", day.atStartOfDay(GUYANA).toOffsetDateTime())
                .param("to", day.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                .query(Long.class)
                .single();
    }

    /** {@link UserLogins#withheldUsers} as {@code reader} sees it. */
    private Set<UUID> withheldUsersFor(String reader) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(reader))) {
            return logins.withheldUsers();
        }
    }

    private static List<Instant> allTimes(List<JsonNode> pages) {
        List<Instant> all = new ArrayList<>();
        pages.forEach(page -> all.addAll(times(page)));
        return all;
    }

    /**
     * A department the reader's catalog does not know counts as sealed (section 5a (e)): a fixture department's row,
     * inserted after the catalog was read and without evicting it, is neither listed nor counted nor offered, although
     * the department table already lists it; after the eviction it is (the positive control). The department is sealed
     * afterwards (with the eviction), so no later page of this class lists it.
     */
    @Test
    void aDepartmentMissingFromTheCatalogIsHiddenFromTheAuditPage() throws Exception {
        LocalDate day = nextDay();
        insert(at(day, 9), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", HAEM_CHEM, "{}");
        String range = "from=" + day + "&to=" + day;
        accessContexts.evictDepartments();
        assertThat(total(ok(ADMIN, AUDIT + "?" + range)))
                .as("the catalog is read now")
                .isEqualTo(1);
        UUID late = UUID.randomUUID();
        String lateCode = "late-audit-" + Long.toString(System.nanoTime(), 36);
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Late audit fixture (test only)', 'STANDARD', false, false, false)
                        """).param("id", late).param("code", lateCode).update();
        try {
            insert(at(day, 10), HAEM_CHEM_ENTRY, "RESULT_RECORDED", "RESULT", late, "{}");
            assertThat(rowsOfDepartment(late, day))
                    .as("positive control: the row is in the table")
                    .isOne();
            assertThat(departmentDirectory.findAll())
                    .as("positive control: the department table lists it")
                    .extracting(DepartmentDirectory.Department::id)
                    .contains(late);

            for (String reader : List.of(ADMIN, DIRECTOR)) {
                JsonNode page = ok(reader, AUDIT + "?" + range);
                assertThat(total(page)).as("%s, stale catalog", reader).isEqualTo(1);
                assertThat(departmentsOf(page)).containsExactly("haem-chem");
                assertThat(offered(page)).doesNotContain(lateCode);
                assertThat(total(ok(reader, AUDIT + "?action=RESULT_RECORDED&" + range)))
                        .isEqualTo(1);
            }

            accessContexts.evictDepartments();
            for (String reader : List.of(ADMIN, DIRECTOR)) {
                JsonNode page = ok(reader, AUDIT + "?" + range);
                assertThat(total(page)).as("%s, after the eviction", reader).isEqualTo(2);
                assertThat(departmentsOf(page)).containsExactly(lateCode, "haem-chem");
                assertThat(offered(page)).contains(lateCode);
            }
        } finally {
            jdbc.sql("UPDATE department SET restricted = true, sealed = true WHERE id = :id")
                    .param("id", late)
                    .update();
            accessContexts.evictDepartments();
        }
    }

    /** The sealed fixture department, a lab head granted only there, and one also granted Data entry in Haem/Chem. */
    private void sealedFixture() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealed audit fixture (test only)', 'SENSITIVE', true, true, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", SEALED).param("code", SEALED_CODE).update();
        user(SEALED_HEAD, "LAB_HEAD", SEALED);
        user(SEALED_MIXED, "LAB_HEAD", SEALED);
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                           AND NOT EXISTS (SELECT 1 FROM user_department_role g
                                            WHERE g.user_id = :user AND g.department_id = :department)
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId(SEALED_MIXED))
                .param("department", HAEM_CHEM)
                .update();
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    private long rowsOfDepartment(UUID department, LocalDate day) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE department_id = :department AND occurred_at >= :from AND occurred_at < :to
                        """)
                .param("department", department)
                .param("from", day.atStartOfDay(GUYANA).toOffsetDateTime())
                .param("to", day.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                .query(Long.class)
                .single();
    }

    /** The department code of each row of the page, or {@code none}, in the page's order. */
    private static List<String> departmentsOf(JsonNode page) {
        List<String> departments = new ArrayList<>();
        items(page)
                .forEach(row -> departments.add(
                        row.get("department").isNull()
                                ? "none"
                                : row.at("/department/code").asString()));
        return departments;
    }

    /** The department codes the page offers for the filter. */
    private static List<String> offered(JsonNode page) {
        List<String> offered = new ArrayList<>();
        page.get("departments").forEach(each -> offered.add(each.get("code").asString()));
        return offered;
    }

    private static List<String> listingTypes(Page<AuditEvent> page) {
        return page.getContent().stream().map(AuditEvent::getEntityType).toList();
    }

    /** The response body without {@code instance} (the request path), for comparing two refusals. */
    private JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) json(result);
        body.remove("instance");
        return body;
    }

    // ---- keyset paging helpers (plan M1.12) ----

    /**
     * 120 rows one minute apart from 01:00 on a fixture day, entity types {@code MIX_0} to {@code MIX_119}: even rows
     * Haem/Chem RESULT_RECORDED (60), rows 1, 5, 9, ... Haem/Chem EXPORT_CREATED (30), rows 3, 11, 19, ... the
     * restricted department's RESULT_RECORDED (15), rows 7, 15, 23, ... QC_RUN_REOPENED of no department (15).
     */
    private LocalDate mixedDay() {
        LocalDate day = nextDay();
        Instant start = at(day, 1);
        for (int i = 0; i < 120; i++) {
            Instant time = start.plusSeconds(60L * i);
            String type = "MIX_" + i;
            if (i % 2 == 0) {
                insertKeyed(time, HAEM_CHEM_ENTRY, "RESULT_RECORDED", HAEM_CHEM, type);
            } else if (i % 4 == 1) {
                insertKeyed(time, HAEM_CHEM_HEAD, "EXPORT_CREATED", HAEM_CHEM, type);
            } else if (i % 8 == 3) {
                insertKeyed(time, RESTRICTED_ENTRY, "RESULT_RECORDED", RESTRICTED, type);
            } else {
                insertKeyed(time, null, "QC_RUN_REOPENED", null, type);
            }
        }
        return day;
    }

    /** One row whose entity type names it; returns its (audit row) id. */
    private UUID insertKeyed(Instant at, String actor, String action, UUID department, String entityType) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, department_id)
                        VALUES (:id, :eventId, :at, CAST(:actor AS uuid), :action, :entityType,
                                CAST(:department AS uuid))
                        """)
                .param("id", id)
                .param("eventId", UUID.randomUUID())
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("actor", actor == null ? null : userId(actor))
                .param("action", action)
                .param("entityType", entityType)
                .param("department", department)
                .update();
        return id;
    }

    /** The id of the row of {@code day} with this entity type (the types repeat on each fixture day). */
    private UUID rowIdOf(LocalDate day, String entityType) {
        return jdbc.sql("""
                        SELECT id FROM audit_event
                         WHERE entity_type = :type AND occurred_at >= :from AND occurred_at < :to
                        """)
                .param("type", entityType)
                .param("from", day.atStartOfDay(GUYANA).toOffsetDateTime())
                .param("to", day.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime())
                .query(UUID.class)
                .single();
    }

    private Instant occurredAt(UUID row) {
        return jdbc.sql("SELECT occurred_at FROM audit_event WHERE id = :id")
                .param("id", row)
                .query(java.time.OffsetDateTime.class)
                .single()
                .toInstant();
    }

    /**
     * The entity types of the page the list must return: at most {@code limit} rows of the Guyana day (and of the
     * department and action, where given) beyond {@code position} (all from the start without one), the nearest ones,
     * newest first.
     */
    private List<String> expectedTypes(
            LocalDate day, UUID department, String action, KeysetCursor position, int limit) {
        boolean before = position != null && position.direction() == KeysetCursor.Direction.BEFORE;
        StringBuilder sql = new StringBuilder(
                "SELECT entity_type FROM audit_event WHERE occurred_at >= :from AND occurred_at < :to");
        Map<String, Object> params = new java.util.HashMap<>();
        params.put("from", day.atStartOfDay(GUYANA).toOffsetDateTime());
        params.put("to", day.plusDays(1).atStartOfDay(GUYANA).toOffsetDateTime());
        if (department != null) {
            sql.append(" AND department_id = :department");
            params.put("department", department);
        }
        if (action != null) {
            sql.append(" AND action = :action");
            params.put("action", action);
        }
        if (position != null) {
            sql.append(" AND (occurred_at, id) ").append(before ? ">" : "<").append(" (:at, :id)");
            params.put("at", position.at().atOffset(ZoneOffset.UTC));
            params.put("id", position.id());
        }
        String direction = before ? "ASC" : "DESC";
        sql.append(" ORDER BY occurred_at ")
                .append(direction)
                .append(", id ")
                .append(direction)
                .append(" LIMIT :limit");
        params.put("limit", limit);
        List<String> types =
                jdbc.sql(sql.toString()).params(params).query(String.class).list();
        return before ? types.reversed() : types;
    }

    /** Pages from the first, following nextCursor until it is null. */
    private List<JsonNode> walkForward(String reader, String query) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = ok(reader, AUDIT + "?" + query);
        pages.add(page);
        while (!cursorOf(page, "nextCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = ok(
                    reader,
                    AUDIT + "?" + query + "&cursor=" + page.get("nextCursor").asString());
            pages.add(page);
        }
        return pages;
    }

    /** {@code last} and the pages before it, following previousCursor until it is null; first page first. */
    private List<JsonNode> walkBackward(String reader, String query, JsonNode last) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = last;
        pages.addFirst(page);
        while (!cursorOf(page, "previousCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = ok(
                    reader,
                    AUDIT + "?" + query + "&cursor="
                            + page.get("previousCursor").asString());
            pages.addFirst(page);
        }
        return pages;
    }

    /** The cursor field, which every page has (a string, or null at that end). */
    private static JsonNode cursorOf(JsonNode page, String field) {
        assertThat(page.has(field)).as(field).isTrue();
        return page.get(field);
    }

    /** No previous page on the first, no next page on the last, both on every other page; no offset field (M1.19). */
    private static void assertEnds(List<JsonNode> pages) {
        for (int i = 0; i < pages.size(); i++) {
            assertThat(cursorOf(pages.get(i), "previousCursor").isNull())
                    .as("previous of page %d", i)
                    .isEqualTo(i == 0);
            assertThat(cursorOf(pages.get(i), "nextCursor").isNull())
                    .as("next of page %d", i)
                    .isEqualTo(i == pages.size() - 1);
            assertNoOffsetFields(pages.get(i));
        }
    }

    private static List<String> types(JsonNode page) {
        return items(page).stream().map(row -> row.get("entityType").asString()).toList();
    }

    private static List<String> allTypes(List<JsonNode> pages) {
        List<String> all = new ArrayList<>();
        pages.forEach(page -> all.addAll(types(page)));
        return all;
    }

    private static List<JsonNode> concat(List<JsonNode> first, List<JsonNode> second) {
        List<JsonNode> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    // ---- helpers ----

    private static LocalDate nextDay() {
        return FIRST_FIXTURE_DAY.plusDays(DAYS.getAndIncrement() * 3L);
    }

    private static Instant at(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(GUYANA).toInstant();
    }

    private UUID insert(Instant at, String actor, String action, String entityType, UUID department, String diff) {
        return insert(at, actor, action, entityType, UUID.randomUUID(), department, diff);
    }

    private UUID insert(
            Instant at, String actor, String action, String entityType, UUID entityId, UUID department, String diff) {
        UUID eventId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,
                                                 department_id, diff)
                        VALUES (:id, :eventId, :at, CAST(:actor AS uuid), :action, :entityType, :entityId,
                                CAST(:department AS uuid), CAST(:diff AS jsonb))
                        """)
                .param("id", UUID.randomUUID())
                .param("eventId", eventId)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("actor", actor == null ? null : userId(actor))
                .param("action", action)
                .param("entityType", entityType)
                .param("entityId", entityId)
                .param("department", department)
                .param("diff", diff)
                .update();
        return eventId;
    }

    /** A Serology result row with a chosen id, time and entity type (the tie-break fixture). */
    private void insertWithId(UUID id, Instant at, String entityType) {
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, department_id)
                        VALUES (:id, :eventId, :at, :actor, 'RESULT_RECORDED', :entityType, :department)
                        """)
                .param("id", id)
                .param("eventId", UUID.randomUUID())
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("actor", userId(SEROLOGY_ENTRY))
                .param("entityType", entityType)
                .param("department", SEROLOGY)
                .update();
    }

    private JsonNode ok(String user, String path) throws Exception {
        MvcResult result = getAs(user, path);
        assertThat(result.getResponse().getStatus()).as("%s %s", user, path).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).startsWith("application/json");
        return json(result);
    }

    private static List<JsonNode> items(JsonNode page) {
        List<JsonNode> items = new ArrayList<>();
        page.get("items").forEach(items::add);
        return items;
    }

    private static long total(JsonNode page) {
        return page.get("totalItems").asLong();
    }

    private static List<Instant> times(JsonNode page) {
        return items(page).stream()
                .map(row -> Instant.parse(row.get("occurredAt").asString()))
                .toList();
    }

    /** {@link #assertRow(JsonNode, Instant, String, String, String, String, String, String)}: no actor is SYSTEM. */
    private static void assertRow(
            JsonNode row,
            Instant occurredAt,
            String actor,
            String action,
            String entityType,
            String departmentCode,
            String departmentName) {
        assertRow(
                row,
                occurredAt,
                actor,
                actor == null ? "SYSTEM" : "USER",
                action,
                entityType,
                departmentCode,
                departmentName);
    }

    /**
     * One row, its actor kind included (M3.7a): {@code actor} is set exactly when the kind is USER; WITHHELD and SYSTEM
     * carry a null actor.
     */
    private static void assertRow(
            JsonNode row,
            Instant occurredAt,
            String actor,
            String actorKind,
            String action,
            String entityType,
            String departmentCode,
            String departmentName) {
        assertThat(Instant.parse(row.get("occurredAt").asString())).isEqualTo(occurredAt);
        assertThat(row.get("actorKind").asString()).as("actor kind").isEqualTo(actorKind);
        if (actor == null) {
            assertThat(row.get("actor").isNull())
                    .as("%s: actor null", actorKind)
                    .isTrue();
        } else {
            assertThat(row.get("actor").asString()).isEqualTo(actor);
        }
        assertThat(row.get("action").asString()).isEqualTo(action);
        assertThat(row.get("entityType").asString()).isEqualTo(entityType);
        if (departmentCode == null) {
            assertThat(row.get("department").isNull()).as("no department: null").isTrue();
        } else {
            assertThat(row.get("department").get("code").asString()).isEqualTo(departmentCode);
            if (departmentName != null) {
                assertThat(row.get("department").get("name").asString()).isEqualTo(departmentName);
            }
        }
    }

    /**
     * A role login with the seed password and one grant (created once per database): in {@code department}, or, with
     * none, an all-departments grant (M3.4b's quality assurance holder).
     */
    private void user(String username, String role, UUID department) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, CAST(:department AS uuid), r.id, r.all_departments FROM role r
                         WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", id)
                .param("department", department)
                .param("role", role)
                .update();
    }
}
