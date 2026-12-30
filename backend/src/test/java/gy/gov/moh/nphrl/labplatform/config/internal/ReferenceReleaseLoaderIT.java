package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceReleaseLoaded;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one ordered path of 5e (a) in real starts (main-application plan, stage 6, step M6.1): releases stored and
 * audited across starts, their immutability, and the one transaction. <b>Each test method has its own container</b>
 * (an instance {@code @Container}), because releases are committed across starts and the store is append-only; each
 * start's context is closed by the test.
 *
 * <p><b>Every count is relative to the tree the case starts on, never a literal</b> (5e's test table): the expected set
 * is what {@link ReferenceReleaseReader} lists from that tree, one (kind, number) per current and history file of each
 * kind read as releases. From M6.2 the shipped tree also holds antibiotics, from M6.3 facilities, from M6.4 markers and
 * organisms, from M6.6 two more kinds and from M6.8 code maps; none of those moves an assertion here.
 *
 * <p>The markers fixture is written by {@link MarkersFixture#release} and added with {@link ConfigTree#addRelease},
 * which numbers it after whatever the tree holds: in M6.1 to M6.3 release 1, culture v3's six markers read from the
 * shipped form; from M6.4, when {@code markers.json} ships, release 2, a note-only release over it, so its counts stay
 * 0, 0, 0 (Erratum 1 to 5e, E6). The profile is {@code test} (no user seeding), except in M6.3's registration case
 * and M6.9's cards endpoint case, which need the seeded role logins and so start under {@code ci}. Who may read the
 * release rows is proven in {@code AuditEventsApiIT} (E9); this class pins that the loader's row has exactly the
 * columns that case reads. Synthetic only: a fake test-only secret.
 */
@Testcontainers
class ReferenceReleaseLoaderIT {

    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-reference-release-jwt-secret-000000000";

    private static final String ACTION = "REFERENCE_RELEASE_LOADED";

    /** The diff keys of 5e (f), exactly. */
    private static final Set<String> DIFF_KEYS = Set.of(
            "kind",
            "release",
            "checksum",
            "added",
            "changed",
            "retired",
            "approvedByRole",
            "approvedOn",
            "confirmed",
            "source");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path temp;

    // ---- stored and audited, once ----

    @Test
    void theFirstStartStoresEveryReleaseOfTheTreeWithOneAuditRowEachAndASecondStartWritesNoRow() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("first");
        Set<String> expected = releasesOf(tree);
        int markers = MarkersFixture.currentNumber(tree);
        assertThat(expected).contains("MARKERS/" + markers);

        start(tree).close();

        assertThat(storedReleases()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(auditedReleases())
                .as("exactly one audit row per stored release, matched by the diff's kind and release")
                .containsExactlyInAnyOrderElementsOf(expected);
        String releaseId =
                single("SELECT id::text FROM reference_release WHERE kind = 'MARKERS' AND release = ?", markers);
        Map<String, String> row = auditRow(ReferenceKind.MARKERS, markers);
        assertThat(row.get("actor_id")).as("a system event: no actor").isNull();
        assertThat(row.get("department_id")).as("reference data: no department").isNull();
        assertThat(row.get("entity_type")).isEqualTo("REFERENCE_RELEASE");
        assertThat(row.get("entity_id")).isEqualTo(releaseId);
        JsonNode diff = JSON.readTree(row.get("diff"));
        assertThat(Set.copyOf(diff.propertyNames())).isEqualTo(DIFF_KEYS);
        assertThat(diff.get("source").asString())
                .isEqualTo(ReferenceReleaseLoaded.SOURCE)
                .isEqualTo("config-load");
        assertThat(diff.get("kind").asString()).isEqualTo("MARKERS");
        assertThat(diff.get("release").intValue()).isEqualTo(markers);
        assertThat(diff.get("checksum").asString())
                .isEqualTo(single(
                        "SELECT checksum FROM reference_release WHERE kind = 'MARKERS' AND release = ?", markers))
                .isEqualTo(fileOf(tree, ReferenceKind.MARKERS, markers).checksum());
        assertThat(List.of(
                        diff.get("added").intValue(),
                        diff.get("changed").intValue(),
                        diff.get("retired").intValue()))
                .as("markers are stored, not projected, in M6.1: no row written")
                .containsExactly(0, 0, 0);
        ReleaseFile file = fileOf(tree, ReferenceKind.MARKERS, markers);
        assertThat(diff.get("approvedByRole").asString())
                .isEqualTo(file.header().approvedByRole().name());
        assertThat(diff.get("approvedOn").asString())
                .isEqualTo(file.header().approvedOn().toString());
        assertThat(diff.get("confirmed").booleanValue()).isEqualTo(file.header().confirmed());

        List<String> releasesAfterFirst = releaseRows();
        long auditAfterFirst = auditCount();

        start(tree).close();

        assertThat(releaseRows())
                .as("a restart with no new release stores nothing")
                .isEqualTo(releasesAfterFirst);
        assertThat(auditCount()).as("and writes no audit row").isEqualTo(auditAfterFirst);
    }

    @Test
    void oneMoreReleaseIsStoredWithExactlyOneMoreAuditRow() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("one-more");
        start(tree).close();
        Set<String> before = storedReleases();
        List<String> auditedBefore = auditedReleases();
        int markers = MarkersFixture.currentNumber(tree);

        tree.addRelease("markers", MarkersFixture.noteOnly("A changed note, nothing else."));
        start(tree).close();

        assertThat(storedReleases()).isEqualTo(union(before, "MARKERS/" + (markers + 1)));
        List<String> audited = new ArrayList<>(auditedBefore);
        audited.add("MARKERS/" + (markers + 1));
        assertThat(auditedReleases()).containsExactlyInAnyOrderElementsOf(audited);
        JsonNode diff =
                JSON.readTree(auditRow(ReferenceKind.MARKERS, markers + 1).get("diff"));
        assertThat(List.of(
                        diff.get("added").intValue(),
                        diff.get("changed").intValue(),
                        diff.get("retired").intValue()))
                .as("a note-only release changes no row")
                .containsExactly(0, 0, 0);
    }

    /**
     * Codex round 4, finding 1: two unseen releases in one start, each with its own release row and its own audit row.
     * The order of processing is not asserted here: every release of a start has the same {@code loaded_at}, and
     * UUIDv7 ids are not monotonic within a millisecond, so nothing stored shows it; M6.2b's case (a) carries it.
     */
    @Test
    void twoUnseenReleasesAreStoredWithTwoAuditRowsEachMatchingItsOwnRelease() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("two-more");
        start(tree).close();
        Set<String> before = storedReleases();
        long auditBefore = auditCount();
        int markers = MarkersFixture.currentNumber(tree);

        tree.addRelease("markers", MarkersFixture.noteOnly("Second note."))
                .addRelease("markers", MarkersFixture.noteOnly("Third note."));
        start(tree).close();

        assertThat(storedReleases())
                .isEqualTo(union(union(before, "MARKERS/" + (markers + 1)), "MARKERS/" + (markers + 2)));
        assertThat(auditCount()).isEqualTo(auditBefore + 2);
        for (int release : List.of(markers + 1, markers + 2)) {
            String releaseId =
                    single("SELECT id::text FROM reference_release WHERE kind = 'MARKERS' AND release = ?", release);
            Map<String, String> row = auditRow(ReferenceKind.MARKERS, release);
            assertThat(row.get("entity_id")).as("release " + release).isEqualTo(releaseId);
            assertThat(JSON.readTree(row.get("diff")).get("checksum").asString())
                    .isEqualTo(fileOf(tree, ReferenceKind.MARKERS, release).checksum());
        }
    }

    /**
     * The first start on an empty database with several releases shipped stores every one of them, each audited. The
     * order is not observable here either (see above), so the stored set and each release's own checksum are asserted.
     */
    @Test
    void theFirstStartOnAnEmptyDatabaseWithSeveralReleasesStoresThemAll() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("several");
        tree.addRelease("markers", MarkersFixture.noteOnly("Second note."))
                .addRelease("markers", MarkersFixture.noteOnly("Third note."));
        Set<String> expected = releasesOf(tree);
        int markers = MarkersFixture.currentNumber(tree);

        start(tree).close();

        assertThat(storedReleases()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(query("SELECT release::text FROM reference_release WHERE kind = 'MARKERS' ORDER BY release"))
                .as("markers releases 1 to the tree's current number")
                .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, markers)
                        .mapToObj(String::valueOf)
                        .toList());
        assertThat(auditedReleases()).containsExactlyInAnyOrderElementsOf(expected);
        for (int release = 1; release <= markers; release++) {
            assertThat(single("SELECT checksum FROM reference_release WHERE kind = 'MARKERS' AND release = ?", release))
                    .isEqualTo(fileOf(tree, ReferenceKind.MARKERS, release).checksum());
        }
    }

    // ---- immutable once stored ----

    @Test
    void aStoredReleaseWhoseHistoryCopyWasEditedRefusesTheStartAndNothingIsWritten() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("edited");
        int markers = MarkersFixture.currentNumber(tree);
        tree.addRelease("markers", MarkersFixture.noteOnly("Second note."));
        start(tree).close();
        List<String> releases = releaseRows();
        long audit = auditCount();

        tree.edit(
                ConfigTree.historyReleaseFile("markers", markers),
                file -> MarkersFixture.noteOnly("Edited after it was stored.").accept(file));
        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.differs(ReferenceKind.MARKERS, markers)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    /**
     * Erratum 1 to 5e, E7: the realistic mistake, a current file edited in place (on a server whose configuration
     * location is outside the shipped classpath, where {@code PublishedReleaseChecksumsTest} cannot see it). With the
     * edited-history case this covers both halves of "checked for every stored release against its own file": planted
     * fault 1 is red only at the history case, planted fault 1b only at this one.
     */
    @Test
    void aStoredReleaseWhoseCurrentFileWasEditedInPlaceRefusesTheStartAndNothingIsWritten() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("edited-current");
        int markers = MarkersFixture.currentNumber(tree);
        start(tree).close();
        List<String> releases = releaseRows();
        long audit = auditCount();

        tree.edit(
                ReferenceReleaseReader.currentFile(ReferenceKind.MARKERS),
                MarkersFixture.noteOnly("Edited in place after it was stored."));
        assertThat(MarkersFixture.currentNumber(tree)).as("the number is kept").isEqualTo(markers);
        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.differs(ReferenceKind.MARKERS, markers)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    @Test
    void aStoredReleaseWhoseFileIsGoneRefusesTheStartAndNothingIsWritten() throws Exception {
        ConfigTree longer = treeWithMarkersFixture("longer");
        longer.addRelease("markers", MarkersFixture.noteOnly("Second note."));
        int highest = MarkersFixture.currentNumber(longer);
        start(longer).close();
        List<String> releases = releaseRows();
        long audit = auditCount();

        // The same tree one release shorter: the stored highest release has no file.
        ConfigTree shorter = treeWithMarkersFixture("shorter");
        assertThat(MarkersFixture.currentNumber(shorter)).isEqualTo(highest - 1);
        Throwable failure = catchThrowable(() -> start(shorter).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.gone(ReferenceKind.MARKERS, highest)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    /**
     * Unit M6-U1a's privacy review, note 4: a row pre-inserted with the next file's real checksum but other content (the
     * file is public once reviewed) is not taken for that release. Step 2 requires the stored content to be what its
     * checksum describes; the start is refused with the existing "now differs" message and writes nothing.
     */
    @Test
    void aRowPreInsertedWithAFilesChecksumButOtherContentIsNotTakenForTheRelease() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("pre-content");
        start(tree).close();
        int next = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("markers", MarkersFixture.noteOnly("The next release, note only."));
        ReleaseFile file = fileOf(tree, ReferenceKind.MARKERS, next);
        preInsert(file, "{\"x-illustrative\": \"Illustrative values (Decision D12): other content.\"}", null);
        List<String> releases = releaseRows();
        long audit = auditCount();

        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.differs(ReferenceKind.MARKERS, next)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    /**
     * The same review: a stored release whose checksum and content are the file's but whose header column (here the
     * approving role) is not, is refused with "now differs" too: the three header columns must equal the file's header.
     */
    @Test
    void aStoredReleaseWhoseHeaderColumnDiffersFromTheFileIsRefused() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("pre-header");
        start(tree).close();
        int next = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("markers", MarkersFixture.noteOnly("The next release, note only."));
        ReleaseFile file = fileOf(tree, ReferenceKind.MARKERS, next);
        assertThat(file.header().approvedByRole().name()).isNotEqualTo("DIRECTOR");
        preInsert(file, file.content().toString(), "DIRECTOR");
        List<String> releases = releaseRows();
        long audit = auditCount();

        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.differs(ReferenceKind.MARKERS, next)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    /**
     * A release row inserted by SQL as this container's superuser (one account: no class B grants here), with
     * {@code file}'s number and checksum, the given content and, unless {@code role} is given, the file's header.
     */
    private void preInsert(ReleaseFile file, String content, String role) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO reference_release (id, kind, release, checksum, content, approved_by_role,
                                                       approved_on, confirmed, loaded_at)
                        VALUES (?, 'MARKERS', ?, ?, CAST(? AS jsonb), ?, ?, ?, now())
                        """)) {
            statement.setObject(1, java.util.UUID.randomUUID());
            statement.setInt(2, file.number());
            statement.setString(3, file.checksum());
            statement.setString(4, content);
            statement.setString(
                    5, role != null ? role : file.header().approvedByRole().name());
            statement.setObject(6, file.header().approvedOn());
            statement.setBoolean(7, file.header().confirmed());
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    /**
     * Erratum 1 to 5e, E4: a gap in the stored releases (a middle release missing from the database while a later one
     * is stored) is refused with its own message. Such a gap can be made only by the owner, who is not bound by class
     * B; here the container's superuser deletes the row. Without the check the start would fail later, on the unique key
     * (kind, release), when release n is inserted again (planted fault 7).
     */
    @Test
    void aGapInTheStoredReleasesRefusesTheStartAndNothingIsWritten() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("stored-gap");
        tree.addRelease("markers", MarkersFixture.noteOnly("Second note."))
                .addRelease("markers", MarkersFixture.noteOnly("Third note."));
        int highest = MarkersFixture.currentNumber(tree);
        start(tree).close();
        assertThat(query("SELECT release::text FROM reference_release WHERE kind = 'MARKERS' ORDER BY release"))
                .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, highest)
                        .mapToObj(String::valueOf)
                        .toList());

        // M6.4: from M6.4 markers are projected, and the release's membership rows carry a key to it, so the superuser
        // deletes them first. Set-up only: the case's assertions are unchanged.
        deleteMembershipsOf(highest - 1);
        update("DELETE FROM reference_release WHERE kind = 'MARKERS' AND release = ?", highest - 1);
        List<String> releases = releaseRows();
        long audit = auditCount();
        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.storedGap(ReferenceKind.MARKERS, highest - 1)));
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount()).isEqualTo(audit);
    }

    // ---- one transaction ----

    /**
     * Second reading before round 5, point 1: a failure raised only in step 4, in the last of several unseen releases.
     * Release k+1 adds a test-only marker and release k+2 leaves it out. The "leaves out" check runs for release k+2
     * after release k+1's release row and audit row are written; the start is refused, and the database holds neither
     * release nor any new audit row. (A header, text-scan or parser failure is raised in step 1, before any release is
     * processed, so it could not prove the one transaction.)
     */
    @Test
    void aFailureInTheLastOfSeveralUnseenReleasesLeavesNoReleaseAndNoAuditRow() throws Exception {
        ConfigTree tree = treeWithMarkersFixture("one-transaction");
        start(tree).close();
        List<String> releases = releaseRows();
        long audit = auditCount();
        int markers = MarkersFixture.currentNumber(tree);

        tree.addRelease("markers", MarkersFixture.addingTestOnlyMarker())
                .addRelease("markers", MarkersFixture.leavingOutTestOnlyMarker());
        Throwable failure = catchThrowable(() -> start(tree).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.leavesOut(
                                ReferenceKind.MARKERS, markers + 2, MarkersFixture.TEST_ONLY_CODE)));
        assertThat(query("SELECT release::text FROM reference_release WHERE kind = 'MARKERS' AND release > ?", markers))
                .as("neither release k+1 nor k+2 is stored")
                .isEmpty();
        assertThat(releaseRows()).isEqualTo(releases);
        assertThat(auditCount())
                .as("release k+1's audit row was rolled back with it")
                .isEqualTo(audit);
    }

    // ---- helpers ----

    /** A copy of the real configuration in its own folder, with the markers fixture as its next markers release. */
    private ConfigTree treeWithMarkersFixture(String folder) throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(Files.createDirectory(temp.resolve(folder)));
        return tree.addRelease("markers", MarkersFixture.release(tree));
    }

    /** What {@link ReferenceReleaseReader} lists from {@code tree}: one {@code KIND/number} per release file. */
    private static Set<String> releasesOf(ConfigTree tree) {
        Set<String> releases = new LinkedHashSet<>();
        read(tree).forEach((kind, files) -> files.forEach(file -> releases.add(kind.name() + "/" + file.number())));
        return releases;
    }

    private static ReleaseFile fileOf(ConfigTree tree, ReferenceKind kind, int number) {
        return read(tree).get(kind).get(number - 1);
    }

    private static Map<ReferenceKind, List<ReleaseFile>> read(ConfigTree tree) {
        return new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
    }

    private static Set<String> union(Set<String> set, String element) {
        Set<String> union = new LinkedHashSet<>(set);
        union.add(element);
        return union;
    }

    // ---- M6.3: a facility retired by a committed release, at registration ----

    /** Fake, test-only seed password of the case below (the ci profile seeds the role logins with it). */
    private static final String SEED_PASSWORD = "fake-test-only-reference-release-seed-password";

    /**
     * Main-application plan, stage 6, M6.3: the registration refusal of an inactive facility, through a committed
     * release. A start with a facility release 2 that retires MDRH commits it; registering a Microbiology sample with
     * MDRH through the API is then refused with the list message, and no sample is written. The refusal of a facility
     * made inactive by SQL stays proven in {@code FacilitiesIT}. This start uses the ci profile, which seeds the role
     * logins with a fake password, and the request carries a token signed with this start's own secret (by logging
     * in, as {@code DepartmentIsolationIT}'s token helper does).
     */
    @Test
    void aFacilityRetiredByACommittedReleaseIsRefusedAtRegistration() throws Exception {
        ConfigTree tree = ConfigTree.copyOfRealConfig(Files.createDirectory(temp.resolve("retired")))
                .addRelease("facilities", file -> {
                    for (JsonNode facility : file.get("facilities")) {
                        if (facility.get("code").asString().equals("MDRH")) {
                            ((tools.jackson.databind.node.ObjectNode) facility).put("active", false);
                        }
                    }
                });

        try (ConfigurableApplicationContext context = start(tree, "ci")) {
            List<String> mdrh = query("""
                    SELECT f.active || '|' || r.release FROM facility f
                      JOIN reference_release r ON r.id = f.release_id WHERE f.code = 'MDRH'""");
            assertThat(mdrh).as("release 2 retired MDRH and is committed").containsExactly("false|2");
            String base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port");
            java.net.http.HttpResponse<String> login = post(
                    base + "/api/v1/auth/login",
                    null,
                    null,
                    Map.of("username", "micro.entry", "password", SEED_PASSWORD));
            assertThat(login.statusCode()).as("login").isEqualTo(200);
            String token = JSON.readTree(login.body()).get("accessToken").asString();
            java.net.http.HttpResponse<String> issued =
                    post(base + "/api/v1/operations", token, null, Map.of("kind", "sample", "department", "micro"));
            assertThat(issued.statusCode()).as("idempotency key").isEqualTo(201);
            String key = JSON.readTree(issued.body()).get("key").asString();

            java.net.http.HttpResponse<String> refused =
                    post(base + "/api/v1/samples", token, key, microSample("MDRH"));

            assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
            assertThat(refused.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
            JsonNode errors = JSON.readTree(refused.body()).get("errors");
            assertThat(errors).hasSize(1);
            assertThat(errors.get(0).get("field").asString()).isEqualTo("facilityCode");
            assertThat(errors.get(0).get("message").asString()).isEqualTo("Choose a facility from the list");
            assertThat(single("SELECT count(*)::text FROM sample"))
                    .as("no sample written")
                    .isEqualTo("0");
        }
    }

    // ---- M6.9: the cards endpoint over a committed card release ----

    /**
     * Main-application plan, stage 6, M6.9: {@code GET /api/v1/config/ast-cards} with a card release. {@code AstCards}
     * and the endpoint read the database (5e (d)), so only a committed release can show this. A start on a tree with
     * the fixture card release ({@code TEST_GN1}, {@code TEST_GP1}, made by {@code addRelease}, with the test-only
     * screens they name), which also holds a third test-only card, {@code TEST_GP2}, with {@code active} false (Erratum 3
     * to 5e, E63), and whose first two cards are swapped so that the release's order (TEST_GP1, TEST_GN1, TEST_GP2) is not
     * the codes' order (unit M6-U3's code review round 1, finding 7), commits it; the endpoint then answers the cards in the
     * release's order, each with exactly its property
     * set, {@code active} among them, the retired card with {@code active} false, each card's groups and its entries in
     * the printed order (TEST_GP1's entries are written out of order in the file, and neither card's printed order is its
     * codes' order), the urine-only flag and the screens, the release number {@code addRelease} gave the fixture (read
     * from the tree) and {@code confirmed}. A second start, with one more release that removes one entry (TEST_GN1's
     * position 3), answers without it and with that release's number. Started under {@code ci} for the seeded role
     * logins (a fake password of this class).
     */
    @Test
    void theCardsEndpointAnswersACommittedCardReleaseInThePrintedOrder() throws Exception {
        ConfigTree tree = ConfigTree.copyOfRealConfig(Files.createDirectory(temp.resolve("cards")));
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree));
        tree.addRelease(
                "cards",
                CardsFixture.release(tree)
                        .andThen(CardsFixture.swapping(CardsFixture.GN, CardsFixture.GP))
                        .andThen(CardsFixture.addingRetiredGp2()));
        int first = CardsFixture.currentNumber(tree);
        assertThat(first).as("the fixture is a card release").isPositive();
        boolean confirmed = tree.read(ReferenceReleaseReader.currentFile(ReferenceKind.CARDS))
                .at("/x-release/confirmed")
                .booleanValue();

        JsonNode before;
        try (ConfigurableApplicationContext context = start(tree, "ci")) {
            before = getCards(context);
        }
        assertThat(before.propertyNames()).containsExactlyInAnyOrder("release", "confirmed", "cards");
        assertThat(before.get("release").intValue()).isEqualTo(first);
        assertThat(before.get("confirmed").isBoolean()).isTrue();
        assertThat(before.get("confirmed").booleanValue()).isEqualTo(confirmed);
        assertThat(cardCodes(before))
                .as("the release's order (TEST_GP1 first), not the codes' order")
                .containsExactly(CardsFixture.GP, CardsFixture.GN, CardsFixture.GP2);
        for (JsonNode card : before.get("cards")) {
            assertThat(card.propertyNames())
                    .as(card.get("code").asString())
                    .containsExactlyInAnyOrder("code", "name", "active", "groups", "entries");
            assertThat(card.get("active").isBoolean())
                    .as(card.get("code").asString())
                    .isTrue();
            for (JsonNode entry : card.get("entries")) {
                assertThat(entry.propertyNames())
                        .containsExactlyInAnyOrder("position", "kind", "antibioticCode", "screenTestCode", "urineOnly");
            }
        }
        JsonNode gn = before.at("/cards/1");
        assertThat(gn.get("name").asString()).isEqualTo("Test Gram-negative card 1 (test only)");
        assertThat(gn.get("active").booleanValue()).isTrue();
        assertThat(strings(gn.get("groups"))).containsExactly("ENTEROBACTERALES");
        assertThat(entries(gn))
                .as("TEST_GN1 in its printed order, not its codes' order")
                .containsExactly(
                        "1|ANTIBIOTIC|AMP|false",
                        "2|ANTIBIOTIC|SXT|false",
                        "3|ANTIBIOTIC|CIP|false",
                        "4|ANTIBIOTIC|GEN|false",
                        "5|ANTIBIOTIC|NIT|true",
                        "6|SCREEN|" + ScreeningTestsFixture.SCREEN_A + "|false");
        JsonNode gp = before.at("/cards/0");
        assertThat(gp.get("active").booleanValue()).isTrue();
        assertThat(strings(gp.get("groups"))).containsExactly("E_FAECALIS_FAECIUM", "S_AUREUS");
        assertThat(entries(gp))
                .as("TEST_GP1 in its printed order, though the file lists LNZ first")
                .containsExactly(
                        "1|ANTIBIOTIC|OXA|false",
                        "2|ANTIBIOTIC|VAN|false",
                        "3|ANTIBIOTIC|LNZ|false",
                        "4|SCREEN|" + ScreeningTestsFixture.SCREEN_B + "|false");
        assertThat(gn.at("/entries/0/screenTestCode").isNull()).isTrue();
        assertThat(gn.at("/entries/5/antibioticCode").isNull()).isTrue();
        JsonNode retired = before.at("/cards/2");
        assertThat(retired.get("active").booleanValue())
                .as("a retired card is answered, with active false")
                .isFalse();
        assertThat(strings(retired.get("groups"))).containsExactly("S_AUREUS");
        assertThat(entries(retired)).containsExactly("1|ANTIBIOTIC|VAN|false");

        tree.addRelease("cards", CardsFixture.removingEntryAt(CardsFixture.GN, 3));
        int second = CardsFixture.currentNumber(tree);
        assertThat(second).isEqualTo(first + 1);

        JsonNode after;
        try (ConfigurableApplicationContext context = start(tree, "ci")) {
            after = getCards(context);
        }
        assertThat(after.get("release").intValue()).isEqualTo(second);
        assertThat(cardCodes(after)).containsExactly(CardsFixture.GP, CardsFixture.GN, CardsFixture.GP2);
        assertThat(entries(after.at("/cards/1")))
                .as("the removed entry is gone; the others keep their printed places")
                .containsExactly(
                        "1|ANTIBIOTIC|AMP|false",
                        "2|ANTIBIOTIC|SXT|false",
                        "4|ANTIBIOTIC|GEN|false",
                        "5|ANTIBIOTIC|NIT|true",
                        "6|SCREEN|" + ScreeningTestsFixture.SCREEN_A + "|false");
        assertThat(entries(after.at("/cards/0"))).hasSize(4);
        assertThat(after.at("/cards/0/active").booleanValue()).isTrue();
        assertThat(after.at("/cards/2/active").booleanValue())
                .as("still retired in the later release")
                .isFalse();
    }

    /** Logs in as a seeded role login and reads {@code GET /api/v1/config/ast-cards} on the started application. */
    private static JsonNode getCards(ConfigurableApplicationContext context) throws Exception {
        String base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port");
        java.net.http.HttpResponse<String> login = post(
                base + "/api/v1/auth/login",
                null,
                null,
                Map.of("username", "haemchem.entry", "password", SEED_PASSWORD));
        assertThat(login.statusCode()).as("login").isEqualTo(200);
        String token = JSON.readTree(login.body()).get("accessToken").asString();
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create(base + "/api/v1/config/ast-cards"))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        try (java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient()) {
            java.net.http.HttpResponse<String> response =
                    client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            return JSON.readTree(response.body());
        }
    }

    private static List<String> cardCodes(JsonNode answer) {
        List<String> codes = new ArrayList<>();
        answer.get("cards").forEach(card -> codes.add(card.get("code").asString()));
        return codes;
    }

    /** A card's entries as {@code position|kind|code|urineOnly}, in the order answered. */
    private static List<String> entries(JsonNode card) {
        List<String> entries = new ArrayList<>();
        for (JsonNode entry : card.get("entries")) {
            String code = entry.get("antibioticCode").isNull()
                    ? entry.get("screenTestCode").asString()
                    : entry.get("antibioticCode").asString();
            entries.add(
                    entry.get("position").intValue() + "|" + entry.get("kind").asString() + "|" + code + "|"
                            + entry.get("urineOnly").booleanValue());
        }
        return entries;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }

    /** A valid Microbiology registration body naming {@code facilityCode} (synthetic: a made-up patient code). */
    private static Map<String, Object> microSample(String facilityCode) {
        java.time.Instant received = java.time.Instant.now()
                .minus(2, java.time.temporal.ChronoUnit.HOURS)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("department", "micro");
        body.put("patientCode", "P-7F3K9Q");
        body.put("sex", "F");
        body.put("ageBand", "25-34");
        body.put("region", 4);
        body.put(
                "collectedAt",
                received.minus(1, java.time.temporal.ChronoUnit.HOURS).toString());
        body.put("receivedAt", received.toString());
        body.put("priority", "ROUTINE");
        body.put("facilityCode", facilityCode);
        return body;
    }

    /** {@code POST url} with a JSON body, an optional bearer token and an optional idempotency key. */
    private static java.net.http.HttpResponse<String> post(String url, String token, String key, Object body)
            throws Exception {
        java.net.http.HttpRequest.Builder request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        try (java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient()) {
            return client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        }
    }

    /** Starts the application on this method's container with the tree as its configuration location. */
    private ConfigurableApplicationContext start(ConfigTree tree) {
        return start(tree, "test");
    }

    /**
     * The same under {@code profile}: {@code test} (no user seeding) for every case but one; {@code ci} for the
     * registration case, which needs the seeded role logins (their password is a fake one of this class).
     */
    private ConfigurableApplicationContext start(ConfigTree tree, String profile) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=" + profile,
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.config.location=" + tree.location()));
        if (profile.equals("ci")) {
            // As DepartmentIsolationIT's properties: the seed password, and no background recovery or purge.
            args.addAll(List.of(
                    "--labplatform.seed.user-password=" + SEED_PASSWORD,
                    "--labplatform.events.recovery-cron=-",
                    "--labplatform.jobs.purge-cron=-"));
        }
        return application.run(args.toArray(String[]::new));
    }

    private Set<String> storedReleases() throws SQLException {
        return new LinkedHashSet<>(
                query("SELECT kind || '/' || release FROM reference_release ORDER BY kind, release"));
    }

    /** One entry per audit row of the action, as {@code KIND/release} from its diff (a list: a second row would show). */
    private List<String> auditedReleases() throws SQLException {
        return query("SELECT diff->>'kind' || '/' || (diff->>'release') FROM audit_event WHERE action = ?", ACTION);
    }

    /** Every column of every stored release, for "nothing written". */
    private List<String> releaseRows() throws SQLException {
        return query("""
                SELECT id || '|' || kind || '|' || release || '|' || checksum || '|' || approved_by_role || '|'
                       || approved_on || '|' || confirmed || '|' || loaded_at || '|' || md5(content::text)
                  FROM reference_release ORDER BY id""");
    }

    private long auditCount() throws SQLException {
        return Long.parseLong(single("SELECT count(*)::text FROM audit_event WHERE action = ?", ACTION));
    }

    private Map<String, String> auditRow(ReferenceKind kind, int release) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT actor_id::text, department_id::text, entity_type, entity_id::text, diff::text
                          FROM audit_event
                         WHERE action = ? AND diff->>'kind' = ? AND (diff->>'release')::int = ?""")) {
            statement.setString(1, ACTION);
            statement.setString(2, kind.name());
            statement.setInt(3, release);
            try (ResultSet rs = statement.executeQuery()) {
                assertThat(rs.next())
                        .as("an audit row for " + kind + " " + release)
                        .isTrue();
                Map<String, String> row = new java.util.HashMap<>();
                row.put("actor_id", rs.getString(1));
                row.put("department_id", rs.getString(2));
                row.put("entity_type", rs.getString(3));
                row.put("entity_id", rs.getString(4));
                row.put("diff", rs.getString(5));
                assertThat(rs.next())
                        .as("exactly one audit row for " + kind + " " + release)
                        .isFalse();
                return row;
            }
        }
    }

    private String single(String sql, Object... params) throws SQLException {
        List<String> rows = query(sql, params);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private List<String> query(String sql, Object... params) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getString(1));
                }
            }
        }
        return rows;
    }

    /** One statement as the container's superuser (not bound by class B: this container has one account). */
    private void update(String sql, Object... params) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            assertThat(statement.executeUpdate()).as(sql).isEqualTo(1);
        }
    }

    /**
     * M6.4: deletes the membership rows ({@code resistance_marker_group}) of markers
     * release {@code release}, which carry a key to its {@code reference_release} row, as the container's superuser.
     */
    private void deleteMembershipsOf(int release) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement statement = connection.prepareStatement("""
                        DELETE FROM resistance_marker_group
                         WHERE release_id = (SELECT id FROM reference_release WHERE kind = 'MARKERS' AND release = ?)
                        """)) {
            statement.setInt(1, release);
            assertThat(statement.executeUpdate())
                    .as("the release's membership rows")
                    .isPositive();
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }
}
