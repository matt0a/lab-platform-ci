package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import java.io.ByteArrayOutputStream;
import java.io.Serializable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link Audited} (main-application plan, section 5d, part (c); step M4.5a), without an application context: Spring's
 * own Jackson converter ({@link JacksonJsonHttpMessageConverter}, which writes it by its runtime class) writes an
 * {@code Audited} as exactly its body, also as a page and inside a {@code ResponseEntity}; a record implementing
 * {@link AuditedRecord} or {@link AuditedPage} is written with its components only; the fixed {@code toString()}; the
 * tie to its own request; no creator, no {@code Serializable}, no public constructor. (The API description's case, which
 * needs springdoc in an application context, is {@code ReadAuditWrapIT.theApiDescriptionOfAnAuditedAnswerIsThatOfItsBody}.)
 */
class AuditedTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID ID = UUID.fromString("00000000-0000-7000-8000-0000000000a1");

    /** A record implementing the interface, with a marker in a component (no patient identifier). */
    record PlantedRecord(UUID id, String department, String marker) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.SAMPLE;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }

        @Override
        public String toString() {
            return "PlantedRecord[id=" + id + "]";
        }
    }

    /** A page implementing the interface. */
    record PlantedPage(List<PlantedRecord> items, String nextCursor) implements AuditedPage<PlantedRecord> {
        @Override
        public List<PlantedRecord> auditedItems() {
            return items;
        }
    }

    private static final PlantedRecord RECORD = new PlantedRecord(ID, "serology", "MARKER-7F3K9Q");
    private static final PlantedPage PAGE = new PlantedPage(List.of(RECORD, RECORD), "abc");

    /** Answers the same bodies bare and audited (the audit itself is not this test's: the wrapper is made directly). */
    @RestController
    static class Answers {

        @GetMapping("/bare")
        PlantedRecord bare() {
            return RECORD;
        }

        @GetMapping("/audited")
        Audited<PlantedRecord> audited() {
            return new Audited<>(RECORD);
        }

        @GetMapping("/bare-page")
        PlantedPage barePage() {
            return PAGE;
        }

        @GetMapping("/audited-page")
        Audited<PlantedPage> auditedPage() {
            return new Audited<>(PAGE);
        }

        @GetMapping("/entity")
        ResponseEntity<PlantedRecord> entity() {
            return ResponseEntity.ok(RECORD);
        }

        @GetMapping("/audited-entity")
        ResponseEntity<Audited<PlantedRecord>> auditedEntity() {
            return ResponseEntity.ok(new Audited<>(RECORD));
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Answers())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(JSON))
            .build();

    @AfterEach
    void unbind() {
        RequestContextHolder.resetRequestAttributes();
    }

    // ==== Written as its body ====

    @Test
    void springsJacksonConverterWritesAnAuditedRecordAsExactlyTheRecord() throws Exception {
        String bare = body("/bare");

        assertThat(body("/audited")).isEqualTo(bare);
        assertThat(JSON.readTree(bare).get("marker").asString()).isEqualTo("MARKER-7F3K9Q");
    }

    @Test
    void springsJacksonConverterWritesAnAuditedPageAsExactlyThePage() throws Exception {
        String bare = body("/bare-page");

        assertThat(body("/audited-page")).isEqualTo(bare);
        assertThat(JSON.readTree(bare).get("items")).hasSize(2);
    }

    @Test
    void aResponseEntityOfAnAuditedRecordIsWrittenAsTheRecord() throws Exception {
        assertThat(body("/audited-entity")).isEqualTo(body("/entity")).isEqualTo(body("/bare"));
    }

    @Test
    void anAuditedRecordAndAnAuditedPageAreWrittenWithTheirComponentsOnly() {
        JsonNode record = JSON.valueToTree(RECORD);
        JsonNode page = JSON.valueToTree(PAGE);

        assertThat(record.propertyNames()).containsExactlyInAnyOrder("id", "department", "marker");
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("items", "nextCursor");
        assertThat(JSON.writeValueAsString(RECORD)).doesNotContain("audited");
        assertThat(JSON.writeValueAsString(PAGE)).doesNotContain("audited");
    }

    // ==== Never logged with its body ====

    @Test
    void toStringIsTheFixedTextAndShowsNothingOfTheBody() {
        bind(new MockHttpServletRequest());
        Audited<PlantedRecord> audited = new Audited<>(RECORD);

        assertThat(audited.toString())
                .isEqualTo("Audited[body not shown]")
                .doesNotContain(RECORD.toString())
                .doesNotContain(ID.toString())
                .doesNotContain("MARKER");
    }

    // ==== Good for its own request only ====

    @Test
    void anAuditedMadeUnderOneRequestIsNotWrittenUnderAnotherAndNoByteIsOutput() {
        bind(new MockHttpServletRequest());
        Audited<PlantedRecord> audited = new Audited<>(RECORD);
        assertThat(JSON.writeValueAsString(audited)).isEqualTo(JSON.writeValueAsString(RECORD));

        bind(new MockHttpServletRequest());
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        assertThatThrownBy(() -> JSON.writeValue(output, audited))
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("An audited answer is written only in the request it was audited in.");
        assertThat(output.size()).as("bytes written").isZero();

        RequestContextHolder.resetRequestAttributes();
        assertThatThrownBy(audited::body).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anAuditedCannotBeMadeOutsideARequest() {
        RequestContextHolder.resetRequestAttributes();

        assertThatThrownBy(() -> new Audited<>(RECORD)).isInstanceOf(IllegalStateException.class);
    }

    // ==== Made only by ReadAudit ====

    @Test
    void anAuditedCannotBeReadFromJson() {
        assertThatThrownBy(() -> JSON.readValue("{\"id\":\"" + ID + "\"}", Audited.class))
                .isInstanceOf(tools.jackson.core.JacksonException.class);
        assertThatThrownBy(() -> JSON.readValue("\"text\"", Audited.class))
                .isInstanceOf(tools.jackson.core.JacksonException.class);
        assertThat(Serializable.class.isAssignableFrom(Audited.class)).isFalse();
    }

    @Test
    void auditedHasNoPublicConstructorAndIsFinal() {
        assertThat(Arrays.stream(Audited.class.getDeclaredConstructors())
                        .map(Constructor::getModifiers)
                        .filter(Modifier::isPublic))
                .isEmpty();
        assertThat(Arrays.stream(Audited.class.getDeclaredConstructors())
                        .map(Constructor::getModifiers)
                        .filter(Modifier::isProtected))
                .isEmpty();
        assertThat(Modifier.isFinal(Audited.class.getModifiers())).isTrue();
        assertThat(Audited.class.getTypeParameters()).hasSize(1);
    }

    @Test
    void equalityIsObjects() {
        bind(new MockHttpServletRequest());
        Audited<PlantedRecord> first = new Audited<>(RECORD);
        Audited<PlantedRecord> second = new Audited<>(RECORD);

        assertThat(first).isNotEqualTo(second).isEqualTo(first);
    }

    /** The body of a 200 answer (never an error's body, so that two equal errors cannot pass as equal answers). */
    private String body(String path) throws Exception {
        MockHttpServletResponse response = mvc.perform(get(path)).andReturn().getResponse();
        assertThat(response.getStatus()).as(path).isEqualTo(200);
        assertThat(response.getContentAsString()).as(path).isNotBlank();
        return response.getContentAsString();
    }

    private static void bind(MockHttpServletRequest request) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
