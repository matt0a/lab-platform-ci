package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link ReadAudited}'s per-kind table (main-application plan, section 5d, part (a); step M4.5): for each kind a valid
 * instance builds; each required component missing and each forbidden component present is refused; the two text
 * components refuse a free text, and the status any code but {@code ENTERED} and {@code VERIFIED}. The free text is
 * {@code PublishedEventsArchitectureTest.FREE_TEXT} (package-private there; the same letters and spaces here).
 */
class ReadAuditedEventTest {

    /** {@code PublishedEventsArchitectureTest.FREE_TEXT}: letters and spaces only. */
    private static final String FREE_TEXT = "free text with spaces";

    private static final UUID EVENT = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID DEPARTMENT = UUID.fromString("00000000-0000-7000-8000-000000000003");
    private static final UUID ENTITY = UUID.fromString("00000000-0000-7000-8000-000000000004");
    private static final Instant AT = Instant.parse("2026-12-22T15:00:00Z");
    private static final LocalDate FIRST = LocalDate.of(2026, 12, 1);
    private static final LocalDate LAST = LocalDate.of(2026, 12, 21);

    /** A mutable copy of the components, to change one at a time. */
    private record Parts(
            UUID eventId,
            Instant occurredAt,
            UUID actorId,
            ReadKind kind,
            UUID departmentId,
            UUID entityId,
            Integer count,
            Boolean found,
            String testCode,
            String resultStatus,
            LocalDate firstDay,
            LocalDate lastDay,
            ReadPage page) {

        ReadAudited build() {
            return new ReadAudited(
                    eventId,
                    occurredAt,
                    actorId,
                    kind,
                    departmentId,
                    entityId,
                    count,
                    found,
                    testCode,
                    resultStatus,
                    firstDay,
                    lastDay,
                    page);
        }

        Parts with(String component, Object value) {
            return new Parts(
                    component.equals("eventId") ? (UUID) value : eventId,
                    component.equals("occurredAt") ? (Instant) value : occurredAt,
                    component.equals("actorId") ? (UUID) value : actorId,
                    component.equals("kind") ? (ReadKind) value : kind,
                    component.equals("departmentId") ? (UUID) value : departmentId,
                    component.equals("entityId") ? (UUID) value : entityId,
                    component.equals("count") ? (Integer) value : count,
                    component.equals("found") ? (Boolean) value : found,
                    component.equals("testCode") ? (String) value : testCode,
                    component.equals("resultStatus") ? (String) value : resultStatus,
                    component.equals("firstDay") ? (LocalDate) value : firstDay,
                    component.equals("lastDay") ? (LocalDate) value : lastDay,
                    component.equals("page") ? (ReadPage) value : page);
        }
    }

    private static Parts viewed(ReadKind kind) {
        return new Parts(EVENT, AT, ACTOR, kind, DEPARTMENT, ENTITY, 1, null, null, null, null, null, null);
    }

    private static Parts foundLookup() {
        return new Parts(
                EVENT,
                AT,
                ACTOR,
                ReadKind.SAMPLE_LOOKED_UP,
                DEPARTMENT,
                ENTITY,
                null,
                true,
                null,
                null,
                null,
                null,
                null);
    }

    private static Parts refusedLookup() {
        return new Parts(
                EVENT, AT, ACTOR, ReadKind.SAMPLE_LOOKED_UP, null, null, null, false, null, null, null, null, null);
    }

    private static Parts list() {
        return new Parts(
                EVENT,
                AT,
                ACTOR,
                ReadKind.RESULTS_LISTED,
                DEPARTMENT,
                null,
                50,
                null,
                "glucose",
                "VERIFIED",
                FIRST,
                LAST,
                ReadPage.AFTER);
    }

    private static void refused(Parts parts, String message) {
        assertThatThrownBy(parts::build)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    private static void refusedNull(Parts parts, String component) {
        assertThatThrownBy(parts::build)
                .isInstanceOf(NullPointerException.class)
                .hasMessage(component);
    }

    // ==== Valid instances ====

    @Test
    void aValidInstanceOfEveryKindBuilds() {
        assertThat(viewed(ReadKind.SAMPLE_VIEWED).build().count()).isEqualTo(1);
        assertThat(viewed(ReadKind.RESULT_VIEWED).build().entityId()).isEqualTo(ENTITY);
        assertThat(foundLookup().build().found()).isTrue();
        assertThat(refusedLookup().build().departmentId()).isNull();
        ReadAudited list = list().build();
        assertThat(list.count()).isEqualTo(50);
        assertThat(list.page()).isEqualTo(ReadPage.AFTER);
        // Every filter of a list is optional; an empty page counts 0.
        assertThat(new Parts(
                                EVENT,
                                AT,
                                ACTOR,
                                ReadKind.RESULTS_LISTED,
                                DEPARTMENT,
                                null,
                                0,
                                null,
                                null,
                                null,
                                null,
                                null,
                                ReadPage.FIRST)
                        .build()
                        .count())
                .isZero();
    }

    @Test
    void aReadIsNeverASystemEvent() {
        ReadAudited read = list().build();
        assertThat(read.actorId()).isEqualTo(ACTOR);
        assertThat(read.systemAllowed()).isFalse();
        assertThat(read.source()).isNull();
    }

    // ==== Required for every kind ====

    @ParameterizedTest
    @ValueSource(strings = {"eventId", "occurredAt", "actorId", "kind"})
    void everyKindRequiresItsEventIdTimeActorAndKind(String component) {
        refusedNull(list().with(component, null), component);
        refusedNull(refusedLookup().with(component, null), component);
    }

    // ==== The two detail kinds ====

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE_VIEWED", "RESULT_VIEWED"})
    void aDetailReadRequiresItsDepartmentEntityAndACountOfOne(String name) {
        ReadKind kind = ReadKind.valueOf(name);
        refused(viewed(kind).with("departmentId", null), "departmentId is required for " + kind);
        refused(viewed(kind).with("entityId", null), "entityId is required for " + kind);
        refused(viewed(kind).with("count", null), "count is required for " + kind);
        refused(viewed(kind).with("count", 2), "count must be 1 for " + kind);
        refused(viewed(kind).with("count", 0), "count must be 1 for " + kind);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAMPLE_VIEWED", "RESULT_VIEWED"})
    void aDetailReadRefusesTheLookupsAndTheListsComponents(String name) {
        ReadKind kind = ReadKind.valueOf(name);
        refused(viewed(kind).with("found", true), "found must be null for " + kind);
        forbiddenListParts(viewed(kind), kind);
    }

    // ==== The lookup ====

    @Test
    void aLookupRequiresFoundAndTheEntityAndDepartmentExactlyWhenFound() {
        ReadKind kind = ReadKind.SAMPLE_LOOKED_UP;
        refused(foundLookup().with("found", null), "found is required for " + kind);
        refused(foundLookup().with("departmentId", null), "departmentId is required for " + kind);
        refused(foundLookup().with("entityId", null), "entityId is required for " + kind);
        refused(refusedLookup().with("departmentId", DEPARTMENT), "departmentId must be null for " + kind);
        refused(refusedLookup().with("entityId", ENTITY), "entityId must be null for " + kind);
    }

    @Test
    void aLookupRefusesACountAndTheListsComponents() {
        ReadKind kind = ReadKind.SAMPLE_LOOKED_UP;
        refused(foundLookup().with("count", 1), "count must be null for " + kind);
        refused(refusedLookup().with("count", 0), "count must be null for " + kind);
        forbiddenListParts(foundLookup(), kind);
        forbiddenListParts(refusedLookup(), kind);
    }

    // ==== The list ====

    @Test
    void aListRequiresItsDepartmentANonNegativeCountAndItsPage() {
        ReadKind kind = ReadKind.RESULTS_LISTED;
        refused(list().with("departmentId", null), "departmentId is required for " + kind);
        refused(list().with("count", null), "count is required for " + kind);
        refused(list().with("count", -1), "count must not be negative");
        refused(list().with("page", null), "page is required for " + kind);
    }

    @Test
    void aListRefusesAnEntityAndFound() {
        ReadKind kind = ReadKind.RESULTS_LISTED;
        refused(list().with("entityId", ENTITY), "entityId must be null for " + kind);
        refused(list().with("found", false), "found must be null for " + kind);
    }

    // ==== The two text components ====

    @Test
    void theTestCodeAndTheStatusRefuseAFreeText() {
        refused(
                list().with("testCode", FREE_TEXT),
                "testCode must be a code (a letter or digit, then up to 63 letters, digits or _ . : -)");
        refused(
                list().with("resultStatus", FREE_TEXT),
                "resultStatus must be a code (a letter or digit, then up to 63 letters, digits or _ . : -)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"RELEASED", "entered", "PENDING", "ENTERED_"})
    void theStatusRefusesAnyCodeButTheTwo(String status) {
        refused(list().with("resultStatus", status), "resultStatus must be ENTERED or VERIFIED");
    }

    @Test
    void theStatusAcceptsTheTwo() {
        UnaryOperator<Parts> entered = parts -> parts.with("resultStatus", "ENTERED");
        assertThat(entered.apply(list()).build().resultStatus()).isEqualTo("ENTERED");
        assertThat(list().build().resultStatus()).isEqualTo("VERIFIED");
    }

    private static void forbiddenListParts(Parts parts, ReadKind kind) {
        refused(parts.with("testCode", "glucose"), "testCode must be null for " + kind);
        refused(parts.with("resultStatus", "ENTERED"), "resultStatus must be null for " + kind);
        refused(parts.with("firstDay", FIRST), "firstDay must be null for " + kind);
        refused(parts.with("lastDay", LAST), "lastDay must be null for " + kind);
        refused(parts.with("page", ReadPage.FIRST), "page must be null for " + kind);
    }
}
