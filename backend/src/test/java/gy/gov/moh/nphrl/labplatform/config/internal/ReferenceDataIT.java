package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceData;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;

/**
 * The stored releases read back through {@link ReferenceData} (main-application plan, stage 6, step M6.8a,
 * "ReferenceDataIT"), on the isolation tests' shared database, where the start stored release 1 of every shipped kind:
 * {@code release(id)} returns a stored release whole; {@code current} returns the highest; a kind with no release
 * answers empty. Expected values come from the table itself (read by SQL) and from the shipped file (read by a plain
 * JSON parser), never from the class under test. A later release is made by {@link ConfigTree#addRelease} and loaded
 * inside one rolled-back transaction ({@link ReferenceReleaseTx}); numbers are read from the tree.
 */
class ReferenceDataIT extends DepartmentIsolationIT {

    private static final String NOTE = "A note-only markers release of ReferenceDataIT (test only).";

    @Autowired
    private ReferenceData referenceData;

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /**
     * {@code release(id)} returns the stored row whole: every column as {@code reference_release} holds it, and the
     * content equal, in canonical form, to the shipped antibiotic file read as plain JSON (header included).
     */
    @Test
    void releaseByIdReturnsAStoredReleaseWhole() throws IOException {
        UUID id = jdbc.sql("SELECT id FROM reference_release WHERE kind = 'ANTIBIOTICS' AND release = 1")
                .query(UUID.class)
                .single();
        String columns = jdbc.sql("""
                        SELECT kind || '|' || release || '|' || approved_by_role || '|' || approved_on || '|'
                               || confirmed || '|' || checksum
                          FROM reference_release WHERE id = :id
                        """).param("id", id).query(String.class).single();
        OffsetDateTime loadedAt = jdbc.sql("SELECT loaded_at FROM reference_release WHERE id = :id")
                .param("id", id)
                .query(OffsetDateTime.class)
                .single();
        JsonNode shipped;
        try (InputStream in = new ClassPathResource("config/antibiotics.json").getInputStream()) {
            shipped = jsonMapper.readTree(in);
        }

        ReferenceData.Release release = referenceData.release(id).orElseThrow();

        assertThat(release.id()).isEqualTo(id);
        assertThat(release.kind() + "|" + release.number() + "|" + release.approvedByRole() + "|" + release.approvedOn()
                        + "|" + release.confirmed() + "|" + release.checksum())
                .isEqualTo(columns);
        assertThat(release.loadedAt()).isEqualTo(loadedAt.toInstant());
        assertThat(CanonicalJson.write(release.content())).isEqualTo(CanonicalJson.write(shipped));
        assertThat(release.checksum()).isEqualTo(CanonicalJson.sha256(CanonicalJson.write(shipped)));
    }

    /** An unknown id and a null id answer empty. */
    @Test
    void anUnknownIdAnswersEmpty() {
        assertThat(referenceData.release(UUID.fromString("01900000-0000-7000-8000-0000000000ff")))
                .isEmpty();
        assertThat(referenceData.release(null)).isEmpty();
    }

    /**
     * {@code current} returns the highest stored release: release k of the markers on the shared database (its id read
     * by SQL); then, inside one rolled-back transaction, a note-only markers release k+1 is stored, and {@code current}
     * answers it (its number and its note), while {@code release} still answers release k by its id.
     */
    @Test
    void currentReturnsTheHighestStoredRelease(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = MarkersFixture.currentNumber(tree);
        UUID storedK = jdbc.sql("SELECT id FROM reference_release WHERE kind = 'MARKERS' AND release = :k")
                .param("k", k)
                .query(UUID.class)
                .single();
        assertThat(referenceData.current(ReferenceKind.MARKERS).orElseThrow().id())
                .isEqualTo(storedK);
        tree.addRelease("markers", MarkersFixture.noteOnly(NOTE));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            UUID storedNext = jdbc.sql("SELECT id FROM reference_release WHERE kind = 'MARKERS' AND release = :k")
                    .param("k", k + 1)
                    .query(UUID.class)
                    .single();

            ReferenceData.Release current =
                    referenceData.current(ReferenceKind.MARKERS).orElseThrow();
            assertThat(current.id()).isEqualTo(storedNext);
            assertThat(current.number()).isEqualTo(k + 1);
            assertThat(current.content().at("/x-release/note").asString()).isEqualTo(NOTE);
            assertThat(referenceData.release(storedK).orElseThrow().number()).isEqualTo(k);
        });

        assertThat(referenceData.current(ReferenceKind.MARKERS).orElseThrow().id())
                .as("rolled back")
                .isEqualTo(storedK);
    }

    /** No card release ships in stage 6 (M6-Q7), so that kind, with no release, answers empty. */
    @Test
    void aKindWithNoReleaseAnswersEmpty() {
        assertThat(jdbc.sql("SELECT count(*) FROM reference_release WHERE kind = 'CARDS'")
                        .query(Long.class)
                        .single())
                .as("precondition: no card release is stored")
                .isZero();

        assertThat(referenceData.current(ReferenceKind.CARDS)).isEmpty();
    }
}
