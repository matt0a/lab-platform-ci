package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the whole application against an empty PostgreSQL 17 container: Flyway must create the schema
 * and Hibernate must validate every entity against it ({@code ddl-auto=validate}).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LabPlatformApplicationTests {

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void contextLoads() {}

    @Test
    void flywayCreatesTheSchemaFromAnEmptyDatabase() {
        List<String> versions = jdbcClient
                .sql("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank")
                .query(String.class)
                .list();
        assertThat(versions).contains("1");

        Integer registryTables = jdbcClient
                .sql("SELECT count(*) FROM information_schema.tables"
                        + " WHERE table_schema = 'public' AND table_name = 'event_publication'")
                .query(Integer.class)
                .single();
        assertThat(registryTables).isOne();
    }

    @Test
    void jacksonWritesTimesAsIso8601InUtc() {
        String json = jsonMapper.writeValueAsString(
                new TimesSample(Instant.parse("2026-11-16T14:30:00Z"), Duration.ofMinutes(90)));
        assertThat(json).isEqualTo("{\"at\":\"2026-11-16T14:30:00Z\",\"tat\":\"PT1H30M\"}");
    }

    record TimesSample(Instant at, Duration tat) {}
}
