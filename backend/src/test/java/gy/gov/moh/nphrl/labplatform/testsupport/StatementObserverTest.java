package gy.gov.moh.nphrl.labplatform.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver.Entry;
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver.Kind;
import gy.gov.moh.nphrl.labplatformtest.observer.ObserverJpaProbe;
import gy.gov.moh.nphrl.labplatformtest.observer.ObserverProbeRecord;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;

/**
 * {@link StatementObserver} on {@link TwoAccountDatabase}'s shared container (main-application plan, step M4.2c; the
 * contract of section 5d, part (d), part 5, as changed by Erratum 1, E5): each statement path recorded with its text, no
 * bound value in any entry, the backend process of the physical connection, the transaction counter, the order of calls
 * across two connections, the pass-through of {@code unwrap} and {@code isWrapperFor}, the overload
 * {@code prepareStatement(String, String[])} and {@code Statement.getConnection()}.
 *
 * <p>The patient-code-shaped value is made up and matches the seed's format only so the check can find it.
 */
class StatementObserverTest {

    private static final String TABLE = "statement_observer_probe";

    /** The seed's formats, searched without their anchors (as {@code ClinicalSeedIT} pins them). */
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");

    private static final Pattern ACCESSION_NUMBER = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");

    /** Made up; bound, never written into SQL text. */
    private static final String BOUND_CODE = "P-7F3K9Q";

    private final StatementObserver observer = new StatementObserver();

    @BeforeAll
    static void createTheProbeTable() {
        TwoAccountDatabase.ownerJdbc()
                .sql("CREATE TABLE " + TABLE + " (id uuid PRIMARY KEY, note text NOT NULL)")
                .update();
    }

    @AfterAll
    static void dropTheProbeTable() {
        TwoAccountDatabase.ownerJdbc().sql("DROP TABLE " + TABLE).update();
    }

    @AfterEach
    void noIdentifierInAnyCaptureThenCloseThePools() {
        try {
            observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
        } finally {
            // The pools this case took from the shared container (code review round 1, suggestion 4).
            TwoAccountDatabase.closeSharedPools();
        }
    }

    /** The shared handle tracks the pools it hands out and closes them (code review round 1, suggestion 4). */
    @Test
    void theSharedHandleClosesThePoolsItHandedOut() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        HikariDataSource pool = observed.unwrap(HikariDataSource.class);
        assertThat(JdbcClient.create(observed)
                        .sql("SELECT 1")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(pool.isClosed()).isFalse();

        TwoAccountDatabase.closeSharedPools();

        assertThat(pool.isClosed()).isTrue();
    }

    @Test
    void aJdbcClientQueryIsRecordedWithItsTextAndWithoutItsBoundValue() {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        String sql = "SELECT count(*) FROM patient WHERE patient_code = :code";

        assertThat(JdbcClient.create(observed)
                        .sql(sql)
                        .param("code", BOUND_CODE)
                        .query(Long.class)
                        .single())
                .isZero();

        List<Entry> entries = observer.entries();
        assertThat(entries)
                .filteredOn(entry -> entry.kind() == Kind.PREPARE)
                .extracting(Entry::sql)
                .containsExactly("SELECT count(*) FROM patient WHERE patient_code = ?");
        assertThat(entries)
                .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                .extracting(Entry::sql)
                .containsExactly("SELECT count(*) FROM patient WHERE patient_code = ?");
        assertThat(entries)
                .as("the bound value in no entry")
                .noneMatch(entry -> entry.sql() != null && entry.sql().contains(BOUND_CODE));
        assertThat(entries).allMatch(entry -> entry.backendPid() > 0);
    }

    @Test
    void theAssertionOnTextFindsAnIdentifierWrittenAsALiteral() {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        JdbcClient.create(observed)
                .sql("SELECT count(*) FROM patient WHERE patient_code = '" + BOUND_CODE + "'")
                .query(Long.class)
                .single();

        assertThatThrownBy(() -> observer.assertNoText(PATIENT_CODE))
                .isInstanceOf(AssertionError.class)
                .message()
                .doesNotContain(BOUND_CODE);
        observer.clear();
    }

    @Test
    void jdbcTemplateBatchesAreRecordedPlainAndPrepared() {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        JdbcTemplate jdbc = new JdbcTemplate(observed);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String plainFirst = "INSERT INTO " + TABLE + " (id, note) VALUES ('" + first + "', 'plain batch one')";
        String plainSecond = "INSERT INTO " + TABLE + " (id, note) VALUES ('" + second + "', 'plain batch two')";

        jdbc.batchUpdate(plainFirst, plainSecond);
        String prepared = "INSERT INTO " + TABLE + " (id, note) VALUES (?, ?)";
        jdbc.batchUpdate(
                prepared,
                List.of(new Object[] {UUID.randomUUID(), BOUND_CODE}, new Object[] {UUID.randomUUID(), BOUND_CODE}));

        List<Entry> entries = observer.entries();
        assertThat(entries)
                .filteredOn(entry -> entry.kind() == Kind.BATCH_ADD)
                .extracting(Entry::sql)
                .containsExactly(plainFirst, plainSecond, prepared, prepared);
        assertThat(entries)
                .filteredOn(entry -> entry.kind() == Kind.BATCH_EXECUTE)
                .extracting(Entry::sql)
                .containsExactly(null, prepared);
        assertThat(entries)
                .filteredOn(entry -> entry.kind() == Kind.PREPARE)
                .extracting(Entry::sql)
                .containsExactly(prepared);
        assertThat(entries)
                .noneMatch(entry -> entry.sql() != null && entry.sql().contains(BOUND_CODE));
        TwoAccountDatabase.ownerJdbc().sql("DELETE FROM " + TABLE).update();
    }

    @Test
    void aJpaSaveIsRecordedWithItsText() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(
                        ObserverJpaProbe.class, StatementObserver.Install.class)
                .web(WebApplicationType.NONE)
                .initializers(TwoAccountDatabase.shared().contextInitializer())
                .run("--spring.jpa.hibernate.ddl-auto=none")) {
            StatementObserver installed = context.getBean(StatementObserver.class);
            EntityManager entityManager =
                    context.getBean(EntityManagerFactory.class).createEntityManager();
            try {
                entityManager.getTransaction().begin();
                entityManager.persist(new ObserverProbeRecord(UUID.randomUUID(), BOUND_CODE));
                entityManager.flush();
                entityManager.getTransaction().commit();
            } finally {
                entityManager.close();
            }

            List<Entry> entries = installed.entries();
            assertThat(entries)
                    .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                    .extracting(Entry::sql)
                    .anyMatch(sql -> sql.toLowerCase().startsWith("insert into " + TABLE));
            assertThat(entries).anyMatch(entry -> entry.kind() == Kind.COMMIT);
            assertThat(entries)
                    .noneMatch(entry -> entry.sql() != null && entry.sql().contains(BOUND_CODE));
            installed.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
        } finally {
            TwoAccountDatabase.ownerJdbc().sql("DELETE FROM " + TABLE).update();
        }
    }

    @Test
    void aPlainStatementIsRecordedWithItsText() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        try (Connection connection = observed.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1 AS plain_statement_probe");
        }

        assertThat(observer.entries())
                .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                .extracting(Entry::sql)
                .containsExactly("SELECT 1 AS plain_statement_probe");
    }

    @Test
    void twoCheckoutsOfOnePooledConnectionCarryTheSameBackendPid() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        int physical;
        try (Connection connection = observed.getConnection()) {
            physical = connection.unwrap(PGConnection.class).getBackendPID();
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT 'first checkout'");
            }
        }
        try (Connection connection = observed.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("SELECT 'second checkout'");
        }

        assertThat(observer.entries())
                .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                .extracting(Entry::backendPid)
                .containsExactly(physical, physical);
    }

    @Test
    void aCommitRaisesTheTransaction() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        try (Connection connection = observed.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT 'in the first transaction'");
                statement.execute("SELECT 'also in the first transaction'");
                connection.commit();
                statement.execute("SELECT 'in the second transaction'");
                connection.rollback();
            }
            connection.setAutoCommit(true);
        }

        List<Entry> executes = observer.entries().stream()
                .filter(entry -> entry.kind() == Kind.EXECUTE)
                .toList();
        assertThat(executes).hasSize(3);
        assertThat(executes.get(0).transaction()).isEqualTo(executes.get(1).transaction());
        assertThat(executes.get(2).transaction()).isGreaterThan(executes.get(1).transaction());
        assertThat(observer.entries())
                .extracting(Entry::kind)
                .containsSubsequence(
                        Kind.AUTO_COMMIT,
                        Kind.EXECUTE,
                        Kind.EXECUTE,
                        Kind.COMMIT,
                        Kind.EXECUTE,
                        Kind.ROLLBACK,
                        Kind.AUTO_COMMIT);
    }

    @Test
    void theSequenceFollowsTheOrderOfCallsAcrossTwoConnections() throws Exception {
        DataSource one = TwoAccountDatabase.observedRuntimeDataSource(observer);
        DataSource two = TwoAccountDatabase.observedRuntimeDataSource(observer);
        try (Connection first = one.getConnection();
                Connection second = two.getConnection();
                Statement onFirst = first.createStatement();
                Statement onSecond = second.createStatement()) {
            onFirst.execute("SELECT 'call one'");
            onSecond.execute("SELECT 'call two'");
            onFirst.execute("SELECT 'call three'");
        }

        List<Entry> executes = observer.entries().stream()
                .filter(entry -> entry.kind() == Kind.EXECUTE)
                .toList();
        assertThat(executes)
                .extracting(Entry::sql)
                .containsExactly("SELECT 'call one'", "SELECT 'call two'", "SELECT 'call three'");
        assertThat(executes.get(0).sequence()).isLessThan(executes.get(1).sequence());
        assertThat(executes.get(1).sequence()).isLessThan(executes.get(2).sequence());
        assertThat(executes.get(0).backendPid()).isNotEqualTo(executes.get(1).backendPid());
        assertThat(executes.get(0).backendPid()).isEqualTo(executes.get(2).backendPid());
    }

    @Test
    void unwrapReachesThePoolAndThePhysicalConnection() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);

        assertThat(observed.isWrapperFor(HikariDataSource.class)).isTrue();
        assertThat(observed.unwrap(HikariDataSource.class)).isInstanceOf(HikariDataSource.class);
        assertThat(observed.unwrap(HikariDataSource.class).getPoolName()).isEqualTo("two-account-observed");
        try (Connection connection = observed.getConnection()) {
            assertThat(connection.isWrapperFor(PGConnection.class)).isTrue();
            PGConnection physical = connection.unwrap(PGConnection.class);
            assertThat(physical.getClass().getName()).isEqualTo("org.postgresql.jdbc.PgConnection");
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT 'unwrapped'");
            }
            assertThat(observer.entries())
                    .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                    .extracting(Entry::backendPid)
                    .containsExactly(physical.getBackendPID());
        }
    }

    @Test
    void theKeyHolderOverloadIsRecordedWithItsText() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        String sql = "INSERT INTO " + TABLE + " (id, note) VALUES (?, 'key holder')";
        try (Connection connection = observed.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql, new String[] {"id"})) {
            statement.setObject(1, UUID.randomUUID());
            statement.executeUpdate();
        }
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        JdbcClient.create(observed)
                .sql("INSERT INTO " + TABLE + " (id, note) VALUES (:id, 'client key holder')")
                .param("id", UUID.randomUUID())
                .update(keys, "id");

        assertThat(observer.entries())
                .filteredOn(entry -> entry.kind() == Kind.PREPARE)
                .extracting(Entry::sql)
                .containsExactly(sql, "INSERT INTO " + TABLE + " (id, note) VALUES (?, 'client key holder')");
        TwoAccountDatabase.ownerJdbc().sql("DELETE FROM " + TABLE).update();
    }

    @Test
    void aStatementAnswersTheObservedConnection() throws Exception {
        DataSource observed = TwoAccountDatabase.observedRuntimeDataSource(observer);
        try (Connection connection = observed.getConnection();
                Statement statement = connection.createStatement();
                PreparedStatement prepared = connection.prepareStatement("SELECT 'prepared'")) {
            assertThat(statement.getConnection()).isSameAs(connection);
            assertThat(prepared.getConnection()).isSameAs(connection);
            try (Statement again = statement.getConnection().createStatement()) {
                again.execute("SELECT 'through the connection of the statement'");
            }
        }

        assertThat(observer.entries())
                .filteredOn(entry -> entry.kind() == Kind.EXECUTE)
                .extracting(Entry::sql)
                .containsExactly("SELECT 'through the connection of the statement'");
    }
}
