package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged;
import gy.gov.moh.nphrl.labplatform.audit.internal.AuditLogProbe;
import gy.gov.moh.nphrl.labplatform.config.ReferenceReleaseLoaded;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudited;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The actor rule of the main-application plan (section 5d, part (a); step M4.5) on every audited event, and the
 * reviewed list of system events, the condition of A27-U0's privacy review (note 4).
 *
 * <ol>
 *   <li><b>The records.</b> Every class of the main output that implements {@link AuditedEvent} is a record with no
 *       component named {@code source} or {@code systemAllowed} (a component of either name would replace the
 *       interface's method by a per-instance value, or not compile).
 *   <li><b>Fixtures first.</b> Each has a fixture in {@code PublishedEventsArchitectureTest.fixtures()}; this is checked
 *       before any system type is evaluated, because the list below is read from the fixtures.
 *   <li><b>The list.</b> The types whose fixture answers {@code systemAllowed()} true are exactly
 *       {@link #SYSTEM_EVENT_TYPES}, and each listed type's {@code source()} is a code ({@link EventCodes}).
 *   <li><b>The listener</b> ({@code AuditLog}, reached through {@link AuditLogProbe} on a mocked {@link JdbcClient}, so
 *       nothing is written): every audited event of the main output has its listener; a person's event is written with
 *       its actor, and refused without one; a system event is written with no actor and its source in the
 *       {@code diff}, and refused with an actor or a source that is not a code. A refusal is an
 *       {@link IllegalStateException} thrown before any statement, which rolls the publishing transaction back
 *       ({@code ReadAuditIT} shows that on the database).
 * </ol>
 *
 * Each check also runs on planted test-only records, to show it can fail. It lives in this package because
 * {@code PublishedEventsArchitectureTest.fixtures()} is package-private.
 */
class AuditActorRuleTest {

    /**
     * The reviewed list of system events: every event type whose {@code systemAllowed()} is true, each with its reason (no
     * person asked for it). Empty in M4.5; M4.16a added {@code shared.RetentionPurged} and stage 6's M6.1
     * {@code config.ReferenceReleaseLoaded}; stage M3's M3.10 added {@code identity.SessionReaped} (Amendment 27 (h));
     * stage 5 adds {@code imports.ImportBatchSwept} in its own step.
     */
    static final Map<Class<? extends AuditedEvent>, String> SYSTEM_EVENT_TYPES = Map.ofEntries(
            Map.entry(
                    RetentionPurged.class,
                    "a purge by the daily retention job, by JobMaintenance, or by M3's reaper: no person asked for it"),
            Map.entry(
                    ReferenceReleaseLoaded.class,
                    "a reference release loaded from the reviewed configuration files at start-up: no person asked"
                            + " for it"),
            Map.entry(
                    SessionReaped.class,
                    "a session the reaper found past a deadline and ended, on its schedule or at startup after"
                            + " downtime: no person asked for that end (Amendment 27 (h)); source session-reaper."
                            + " Every other end of a session is SessionEnded, with the session's user as its actor"));

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Every class of the main output that implements {@link AuditedEvent} (the interface itself left out). */
    private static final List<Class<?>> AUDITED = MainOutput.classNames().stream()
            .map(MainOutput::load)
            .filter(type -> AuditedEvent.class.isAssignableFrom(type) && !type.isInterface())
            .toList();

    // ==== 1. The records ====

    @Test
    void theWalkFindsTodaysAuditedEvents() {
        // At least these: later stages add their own, which the other checks then cover.
        assertThat(AUDITED)
                .contains(
                        SampleRegistered.class,
                        ResultRecorded.class,
                        NotificationAcknowledged.class,
                        ExportGenerated.class,
                        ReadAudited.class,
                        RetentionPurged.class,
                        SessionStarted.class,
                        SessionEnded.class,
                        SessionReaped.class);
    }

    @Test
    void everyAuditedEventIsARecordWithNoComponentNamedSourceOrSystemAllowed() {
        assertThat(componentFindings(AUDITED)).isEmpty();
    }

    @Test
    void aComponentNamedSourceOrSystemAllowedIsFlagged() {
        assertThat(componentFindings(List.of(
                        PlantedSourceComponentEvent.class,
                        PlantedSystemAllowedComponentEvent.class,
                        PlantedPersonEvent.class)))
                .containsExactly(
                        PlantedSourceComponentEvent.class.getName() + " has a component named source",
                        PlantedSystemAllowedComponentEvent.class.getName() + " has a component named systemAllowed");
    }

    // ==== 2. Fixtures first ====

    @Test
    void everyAuditedEventHasAFixture() {
        assertThat(fixtureFindings(AUDITED, PublishedEventsArchitectureTest.fixtures()))
                .as("AuditedEvent records without a fixture in PublishedEventsArchitectureTest.fixtures()")
                .isEmpty();
    }

    @Test
    void anAuditedEventWithoutAFixtureIsFlagged() {
        List<Class<?>> types = new ArrayList<>(AUDITED);
        types.add(PlantedPersonEvent.class);

        assertThat(fixtureFindings(types, PublishedEventsArchitectureTest.fixtures()))
                .containsExactly(PlantedPersonEvent.class.getName());
        assertThatThrownBy(() -> systemAllowedTypes(types, PublishedEventsArchitectureTest.fixtures()))
                .as("the list is not evaluated without every fixture")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedPersonEvent.class.getName());
    }

    // ==== 3. The reviewed list ====

    @Test
    void theSystemEventTypesAreExactlyTheReviewedList() {
        assertThat(systemAllowedTypes(AUDITED, PublishedEventsArchitectureTest.fixtures()))
                .as("event types whose systemAllowed() is true; a new one is added to SYSTEM_EVENT_TYPES after review")
                .containsExactlyInAnyOrderElementsOf(SYSTEM_EVENT_TYPES.keySet());
        assertThat(SYSTEM_EVENT_TYPES.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    @Test
    void aSystemEventTypeNotOnTheListIsFlagged() {
        Set<Class<?>> found = systemAllowedTypes(
                List.of(PlantedSystemEvent.class, PlantedPersonEvent.class),
                Map.<Class<?>, Object[]>of(
                        PlantedSystemEvent.class, new Object[] {null}, PlantedPersonEvent.class, new Object[] {
                            UUID.randomUUID()
                        }));

        assertThat(found).containsExactly(PlantedSystemEvent.class);
        assertThat(found).isNotEqualTo(SYSTEM_EVENT_TYPES.keySet());
    }

    @Test
    void everyListedSystemEventsSourceIsACode() {
        // M4.16a's RetentionPurged is the first listed type (M3.10's SessionReaped another), so this is no longer
        // vacuous.
        assertThat(SYSTEM_EVENT_TYPES).isNotEmpty();
        assertThat(sourceFindings(List.copyOf(SYSTEM_EVENT_TYPES.keySet()), PublishedEventsArchitectureTest.fixtures()))
                .isEmpty();
    }

    /**
     * M4.16a: {@code RetentionPurged}'s source comes from its {@code origin}, so one fixture (the shared map holds one
     * per class) shows one value only. Every {@link RetentionSource} value is built here through the record's public
     * constructor: each is a system event with no actor and a source that is a code.
     */
    @Test
    void everyRetentionSourceGivesARetentionPurgedACodeAsItsSource() {
        assertThat(RetentionSource.values()).isNotEmpty();
        for (RetentionSource origin : RetentionSource.values()) {
            RetentionPurged event =
                    new RetentionPurged(UUID.randomUUID(), Instant.EPOCH, "planted-target", Instant.EPOCH, 0L, origin);

            assertThat(event.systemAllowed()).as(origin.name()).isTrue();
            assertThat(event.actorId()).as(origin.name()).isNull();
            assertThat(EventCodes.requireCode(event.source(), "source"))
                    .as(origin.name())
                    .isEqualTo(origin.code());
        }
    }

    @Test
    void aSystemEventWhoseSourceIsFreeTextIsFlagged() {
        assertThat(sourceFindings(
                        List.of(PlantedFreeTextSourceEvent.class, PlantedSystemEvent.class),
                        Map.<Class<?>, Object[]>of(
                                PlantedFreeTextSourceEvent.class,
                                new Object[] {null},
                                PlantedSystemEvent.class,
                                new Object[] {null})))
                .containsExactly(PlantedFreeTextSourceEvent.class.getName() + "'s source() is not a code");
    }

    // ==== 4. The listener ====

    @Test
    void everyAuditedEventHasItsListenerInTheAuditLog() {
        assertThat(AuditLogProbe.listenedTypes()).containsAll(AUDITED);
    }

    @Test
    void aPersonsEventIsWrittenWithItsActorAndNoSource() {
        for (Class<?> type : personEvents()) {
            Object event =
                    construct(type, PublishedEventsArchitectureTest.fixtures().get(type));
            UUID actor = ((AuditedEvent) event).actorId();
            Recorder recorder = new Recorder();

            AuditLogProbe.deliver(recorder.jdbc, event);

            verify(recorder.statement).param(eq("actorId"), eq(actor), eq(Types.OTHER));
            assertThat(recorder.diff().has("source")).as(type.getName()).isFalse();
        }
    }

    @Test
    void aPersonsEventWithoutAnActorIsRefusedBeforeAnythingIsWritten() {
        assertThat(personEvents()).isNotEmpty();
        for (Class<?> type : personEvents()) {
            Object event = withoutActor(
                    type, PublishedEventsArchitectureTest.fixtures().get(type));
            JdbcClient jdbc = new Recorder().jdbc; // an insert would complete here, not fail

            // catchThrowable, so that a missing refusal names the event type in the failure
            assertThat(catchThrowable(() -> AuditLogProbe.deliver(jdbc, event)))
                    .as(type.getName())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(type.getSimpleName() + " records a person's act and has no actor (fail closed)");
            verifyNoInteractions(jdbc);
        }
    }

    @Test
    void aPlantedPersonsEventWithoutAnActorIsRefused() {
        JdbcClient jdbc = new Recorder().jdbc; // an insert would complete here, not fail

        assertThatThrownBy(() -> AuditLogProbe.record(jdbc, new PlantedPersonEvent(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has no actor");
        verifyNoInteractions(jdbc);
    }

    @Test
    void aSystemEventIsWrittenWithNoActorAndItsSource() {
        Recorder recorder = new Recorder();

        AuditLogProbe.record(recorder.jdbc, new PlantedSystemEvent(null));

        verify(recorder.statement).param(eq("actorId"), isNull(), eq(Types.OTHER));
        assertThat(recorder.diff().get("source").asString()).isEqualTo(PlantedSystemEvent.SOURCE);
    }

    @Test
    void aSystemEventCarryingAnActorIsRefused() {
        JdbcClient jdbc = new Recorder().jdbc; // an insert would complete here, not fail

        assertThatThrownBy(() -> AuditLogProbe.record(jdbc, new PlantedSystemEvent(UUID.randomUUID())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PlantedSystemEvent is a system event and must not carry an actor");
        verifyNoInteractions(jdbc);
    }

    @Test
    void aSystemEventWhoseSourceIsNotACodeIsRefused() {
        JdbcClient jdbc = new Recorder().jdbc; // an insert would complete here, not fail

        assertThatThrownBy(() -> AuditLogProbe.record(jdbc, new PlantedFreeTextSourceEvent(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PlantedFreeTextSourceEvent is a system event whose source is not a code");
        assertThatThrownBy(() -> AuditLogProbe.record(jdbc, new PlantedNoSourceEvent(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PlantedNoSourceEvent is a system event whose source is not a code");
        verifyNoInteractions(jdbc);
    }

    // ==== The checks, on any set of types ====

    static List<String> componentFindings(Collection<? extends Class<?>> types) {
        List<String> findings = new ArrayList<>();
        for (Class<?> type : types) {
            if (!type.isRecord()) {
                findings.add(type.getName() + " is not a record");
                continue;
            }
            for (RecordComponent component : type.getRecordComponents()) {
                if (component.getName().equals("source") || component.getName().equals("systemAllowed")) {
                    findings.add(type.getName() + " has a component named " + component.getName());
                }
            }
        }
        return findings;
    }

    static List<String> fixtureFindings(Collection<? extends Class<?>> types, Map<Class<?>, Object[]> fixtures) {
        return types.stream()
                .filter(type -> !fixtures.containsKey(type))
                .map(Class::getName)
                .sorted()
                .toList();
    }

    /** The types whose fixture answers {@code systemAllowed()} true; fails first if any type has no fixture. */
    static Set<Class<?>> systemAllowedTypes(Collection<? extends Class<?>> types, Map<Class<?>, Object[]> fixtures) {
        List<String> missing = fixtureFindings(types, fixtures);
        if (!missing.isEmpty()) {
            throw new AssertionError("AuditedEvent records without a fixture: " + missing);
        }
        Set<Class<?>> system = new LinkedHashSet<>();
        for (Class<?> type : types) {
            if (((AuditedEvent) construct(type, fixtures.get(type))).systemAllowed()) {
                system.add(type);
            }
        }
        return system;
    }

    static List<String> sourceFindings(Collection<? extends Class<?>> listed, Map<Class<?>, Object[]> fixtures) {
        List<String> findings = new ArrayList<>();
        for (Class<?> type : listed) {
            String source = ((AuditedEvent) construct(type, fixtures.get(type))).source();
            try {
                EventCodes.requireCode(source, "source");
            } catch (NullPointerException | IllegalArgumentException notACode) {
                findings.add(type.getName() + "'s source() is not a code");
            }
        }
        return findings;
    }

    // ==== Helpers ====

    /** The audited events of the main output that are not system events (by their fixtures). */
    private static List<Class<?>> personEvents() {
        Set<Class<?>> system = systemAllowedTypes(AUDITED, PublishedEventsArchitectureTest.fixtures());
        return AUDITED.stream().filter(type -> !system.contains(type)).toList();
    }

    private static Object construct(Class<?> record, Object[] arguments) {
        Class<?>[] types = Stream.of(record.getRecordComponents())
                .map(RecordComponent::getType)
                .toArray(Class<?>[]::new);
        try {
            Constructor<?> canonical = record.getDeclaredConstructor(types);
            return canonical.newInstance(arguments);
        } catch (InvocationTargetException refused) {
            throw new AssertionError(record.getName() + "'s fixture is refused", refused.getCause());
        } catch (ReflectiveOperationException unusable) {
            throw new AssertionError(record.getName() + "'s canonical constructor", unusable);
        }
    }

    /**
     * An instance of {@code record}, of exactly that class, that answers like the fixture except {@code actorId()}, which
     * is null: a mock delegating to the fixture's instance, because each audited record's own constructor refuses a null
     * actor, so only a faulty producer could make one. Every other method (such as {@code systemAllowed()}) is the
     * record's own, answered by the fixture.
     */
    private static Object withoutActor(Class<?> record, Object[] fixture) {
        AuditedEvent real = (AuditedEvent) construct(record, fixture);
        AuditedEvent event = (AuditedEvent) mock(record, withSettings().defaultAnswer(delegatesTo(real)));
        doReturn(null).when(event).actorId();
        assertThat(event.getClass()).isSameAs(record);
        assertThat(event.actorId()).isNull();
        assertThat(event.systemAllowed()).isEqualTo(real.systemAllowed());
        return event;
    }

    /** A mocked {@link JdbcClient} that records the one insert's parameters. */
    private static final class Recorder {

        final JdbcClient jdbc = mock(JdbcClient.class);
        final JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);

        Recorder() {
            when(jdbc.sql(anyString())).thenReturn(statement);
        }

        JsonNode diff() {
            ArgumentCaptor<Object> diff = ArgumentCaptor.forClass(Object.class);
            verify(statement).param(eq("diff"), diff.capture());
            return JSON.readTree((String) diff.getValue());
        }
    }

    // ==== Planted records (test only; never published) ====

    /** A component named {@code source}: replaces the interface's method by a per-instance value. */
    record PlantedSourceComponentEvent(UUID actorId, String source) implements AuditedEvent {}

    /** A component named {@code systemAllowed}: the same, for the other method. */
    record PlantedSystemAllowedComponentEvent(UUID actorId, boolean systemAllowed) implements AuditedEvent {}

    /** A person's event, as an implementing record is written. */
    record PlantedPersonEvent(UUID actorId) implements AuditedEvent {}

    /** A system event with a code as its source; not on the list. */
    record PlantedSystemEvent(UUID actorId) implements AuditedEvent {

        static final String SOURCE = "planted-system";

        @Override
        public boolean systemAllowed() {
            return true;
        }

        @Override
        public String source() {
            return SOURCE;
        }
    }

    /** A system event whose source is free text. */
    record PlantedFreeTextSourceEvent(UUID actorId) implements AuditedEvent {

        @Override
        public boolean systemAllowed() {
            return true;
        }

        @Override
        public String source() {
            return PublishedEventsArchitectureTest.FREE_TEXT;
        }
    }

    /** A system event that names no source. */
    record PlantedNoSourceEvent(UUID actorId) implements AuditedEvent {

        @Override
        public boolean systemAllowed() {
            return true;
        }
    }
}
