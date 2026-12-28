package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.Source;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged;
import gy.gov.moh.nphrl.labplatform.config.ApprovingRole;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceReleaseLoaded;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudited;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatform.identity.ReadPage;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefused;
import gy.gov.moh.nphrl.labplatform.imports.ImportBatchStaged;
import gy.gov.moh.nphrl.labplatform.imports.ImportStageOutcome;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.BulkDataLoaded;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.RetentionSource;
import gy.gov.moh.nphrl.labplatform.testsupport.JavaSourceLexer;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import gy.gov.moh.nphrl.labplatformtest.events.publishers.PlantedEvent;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.Handle;
import org.springframework.asm.Label;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.asm.SpringAsmInfo;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * <b>These scans guard against oversight, not against intent.</b> They read what the code declares and calls; an event
 * published by reflection, or a listener registered by hand, is a matter for review.
 *
 * <p>Published events carry no free text (plan M2.15, Amendment 25; deferred item 52). A published event can be stored
 * in Spring Modulith's {@code event_publication} table (today for the events of the three transactional listeners that
 * run after commit), and with another event store be written in its log lines. So every published event is a record
 * whose components are ids, codes, counts, times and flags.
 *
 * <p><b>What is read.</b> Every class of the main output folder, in every package ({@link MainOutput#importAll}; code
 * review of M2-U7, round 2), and for the publisher half the source file of each class that publishes.
 *
 * <p><b>Which types</b> (round 1, finding 8: {@code ApplicationModule.getPublishedEvents()} finds jMolecules markers,
 * not publisher calls, so it is not used): the union of two halves, each asserted to find today's types, so neither can
 * silently find nothing.
 * <ul>
 *   <li><b>The publisher half, from the BYTECODE</b> (round 2, finding 3: two rounds each found another spelling that a
 *       text pattern missed, so the text no longer decides where an event is published). Every call AND every method
 *       reference whose target is {@code publishEvent} of an {@code ApplicationEventPublisher} (or any subtype, such as
 *       {@code ApplicationContext}) or {@code multicastEvent} of an {@code ApplicationEventMulticaster}, as ArchUnit
 *       records them with their targets: the form a developer writes (explicit type arguments, a reference, a cast, a
 *       line break) no longer matters. A method reference is refused: no {@code new} stands beside it.
 *   <li><b>The argument, from the instructions</b> (round 3: a text that checks only the argument's beginning let
 *       {@code new BulkDataLoaded(…).toString()} pass, publishing a {@code String}). ArchUnit records calls and their
 *       targets, not what is on the stack, so a short pass over each publishing class's own instructions reads the one
 *       instruction before each call: only a direct construction, with nothing after it and no other path joining, is
 *       accepted, and its type is the event's ({@link #callArguments} says exactly what is accepted and why).
 *   <li><b>The text, kept as round 2 left it.</b> Whether the argument starts with a {@code new} expression, and of
 *       which type, is also read from the source file (comments and literals removed by {@link JavaSourceLexer}). The
 *       text must account for every publication the bytecode holds in that file: the same number of calls, or the file
 *       is refused. Both readings must accept a publication, and the types of both are checked by the rule.
 *   <li><b>The listener half:</b> the application parameter types of every listener method
 *       ({@code @ApplicationModuleListener}, {@code @TransactionalEventListener}, {@code @EventListener}, directly or as a
 *       meta-annotation), and the types named in the annotation itself ({@code @EventListener(SomeEvent.class)}, read
 *       as Spring merges it). "Application" means the application's own code, by where the class was loaded from
 *       ({@link MainOutput#isOwnCode}), not by its name.
 * </ul>
 *
 * <p><b>The rule:</b> each type is a record; each component's type is one of an enumerated list; each {@code String}
 * component (alone or as a list element) is on the reviewed list {@link #STRING_COMPONENTS}, keyed by the record's FULL
 * name, with the source of its value, and its record's constructor refuses a free text ({@value #FREE_TEXT}). The free
 * text is a fixed text of letters and spaces, not a registry marker: an event is not log output, and the marker guard
 * lets a marker's text be taken only by a listed sink (walk, W8).
 *
 * <p><b>Reviewed inventories, by full names</b> (round 1, findings 1 and 3; round 2, finding 2): the publications per
 * source file (by its path), every listener method per annotation ({@link #TODAYS_LISTENERS}, by owner, method and
 * parameter types, each fully qualified), the classes that implement {@code ApplicationListener} and the methods that
 * return one (none today), and the listener methods Spring itself finds compared with the scan's
 * ({@link #theListenerScanEqualsSpringsOwnSearch}).
 *
 * <p><b>Outside these scans:</b> Spring Data's domain events ({@code @DomainEvents}, {@code registerEvent}), which the
 * application does not use; a publication or a listener registration made by reflection or by hand
 * ({@code addApplicationListener}); a listener whose event is a generic payload ({@code PayloadApplicationEvent<T>}),
 * whose {@code T} the listener half does not read (the publisher half still finds every publication).
 */
class PublishedEventsArchitectureTest {

    /** Letters and spaces only: no code rule of today accepts it, and a code pattern widened by a space would. */
    static final String FREE_TEXT = "free text with spaces";

    /** The listener annotations, read directly and as meta-annotations. */
    static final List<Class<?>> LISTENER_ANNOTATIONS =
            List.of(ApplicationModuleListener.class, TransactionalEventListener.class, EventListener.class);

    /** {@code record}'s full name, a dot, and {@code component}: the key of {@link #STRING_COMPONENTS}. */
    static String component(Class<?> record, String component) {
        return record.getName() + "." + component;
    }

    /**
     * The reviewed list: every {@code String} component of a published event, by its record's FULL name (round 2: a
     * record of the same simple name elsewhere is another record), with the source of its value (plan M2.15's table). A
     * new {@code String} component fails until it is added here.
     */
    static final Map<String, String> STRING_COMPONENTS = Map.ofEntries(
            Map.entry(component(SampleRegistered.class, "priority"), "Priority.name() (an enum); EventCodes"),
            Map.entry(
                    component(ExportGenerated.class, "format"),
                    "ExportFormat.code(), or SummaryPdf.FORMAT; EventCodes"),
            Map.entry(
                    component(ExportGenerated.class, "preset"),
                    "the period's preset code, null for a custom period; EventCodes"),
            Map.entry(
                    component(ExportGenerated.class, "facilityCode"),
                    "a facility's code, null unless a culture export names one; EventCodes"),
            Map.entry(component(QcRunRejectRulesAdded.class, "newRuleCodes"), "Westgard rule codes; EventCodes"),
            Map.entry(component(QcRunRejectionCleared.class, "previousStatus"), "REJECTED, validated by the record"),
            Map.entry(
                    component(QcRunRejectionCleared.class, "newStatus"),
                    "WARNING or ACCEPTED, validated by the record"),
            Map.entry(
                    component(ResistancePhenotypesRecorded.class, "phenotypes"),
                    "phenotype codes, validated by the record"),
            Map.entry(component(ResultRecorded.class, "flags"), "ResultFlag codes; EventCodes"),
            // Main-application plan M4.5 (section 5d, part (a)'s inventory table).
            Map.entry(
                    component(ReadAudited.class, "testCode"),
                    "a test's configured code, from the request's validated filter; EventCodes"),
            Map.entry(component(ReadAudited.class, "resultStatus"), "ENTERED or VERIFIED, validated by the record"),
            // Main-application plan 5c (j), S5.10h.
            Map.entry(
                    component(ImportBatchStaged.class, "testCode"),
                    "the profile's test code, from configuration; EventCodes"),
            Map.entry(
                    component(ImportBatchStaged.class, "refusalCode"),
                    "a reader refusal code from a fixed set, null unless REFUSED; EventCodes"),
            Map.entry(component(BulkDataLoaded.class, "source"), "a kebab-case code, validated by the record"),
            // Main-application plan M4.16a (section 5d, part (a)'s inventory table): origin is an enum, and source() is
            // a method, not a component.
            Map.entry(
                    component(RetentionPurged.class, "target"),
                    "RetentionTarget.name(), a fixed kebab-case code; EventCodes"),
            // Main-application plan, stage 6, M6.1 (5e (f)).
            Map.entry(
                    component(ReferenceReleaseLoaded.class, "checksum"),
                    "computed from the release file: the SHA-256 of its canonical JSON, 64 lower-case hexadecimal"
                            + " characters; EventCodes and the record's own pattern"));

    /** Every published event of today: what the publisher scan must find. */
    static final Set<Class<?>> TODAYS_EVENTS = Set.of(
            SampleRegistered.class,
            NotificationAcknowledged.class,
            ExportGenerated.class,
            QcMeasurementRecorded.class,
            QcCorrectiveActionRecorded.class,
            QcRunRejectRulesAdded.class,
            QcRunReopened.class,
            QcRunRejectionCleared.class,
            ResistancePhenotypesRecorded.class,
            ResultRecorded.class,
            BulkDataLoaded.class,
            // Main-application plan M4.5.
            ReadAudited.class,
            // Main-application plan M4.16a.
            RetentionPurged.class,
            ReferenceReleaseLoaded.class,
            // Main-application plan M3.10: the session store's events (ids, enums and a time; no String component).
            SessionStarted.class,
            SessionEnded.class,
            SessionReaped.class,
            // M3.11b: a refused sign-in of a known account (ids, an enum and a time; no String).
            SignInRefused.class,
            // Main-application plan 5c (j), S5.10h.
            ImportBatchStaged.class);

    /** Every class of the main output folder, in every package (round 2). */
    private static final JavaClasses PRODUCTION = MainOutput.importAll();

    /** The planted publishers, one per file ({@code labplatformtest.events.publishers}). */
    private static final JavaClasses PLANTED_PUBLISHERS =
            new ClassFileImporter().importPackages("gy.gov.moh.nphrl.labplatformtest.events.publishers");

    private static final String PLANTED_PUBLISHERS_PATH = "gy/gov/moh/nphrl/labplatformtest/events/publishers/";

    // ==== Today's code ====

    @Test
    void everyPublishedEventMeetsTheRule() {
        Set<Class<?>> types = new LinkedHashSet<>(
                listenedTypes(PRODUCTION).values().stream().flatMap(Set::stream).toList());
        types.addAll(publishedTypes(PRODUCTION, mainSourceRoot()).types());

        assertThat(types)
                .as("the union of both halves; a new event is added to TODAYS_EVENTS after review (plan M2.15)")
                .containsExactlyInAnyOrderElementsOf(TODAYS_EVENTS);
        assertThat(findings(types)).isEmpty();
        assertThat(STRING_COMPONENTS.keySet())
                .as("every reviewed String component still exists")
                .allSatisfy(name -> assertThat(stringComponents(TODAYS_EVENTS)).contains(name));
    }

    /**
     * The count in the name follows Amendment 27 (e)'s count rule and is the sum of the per-file inventory below: 14 on
     * {@code main-app/design}, + 1 for stage 4's M4.5 ({@code ReadAudit}), + 3 for stage 4's M4.16a (the retention job
     * and the jobs purge's two), + 1 for stage 6's M6.1 (the release loader) = nineteen (Erratum 1 to 5e, E14), + 3 for
     * stage M3's M3.10 (the session store: a start, a reaped end, any other end) = twenty-two (merge of unit M3-U4), + 1
     * for stage 5's S5.10h (the staged load) and + 1 for S5.10a (the refused file) = twenty-four (merge of unit M3-U4
     * into unit S5-U4a), + 1 for stage M3's M3.11b (the refused sign-in, {@code SignInAudit}) = twenty-five (merge of
     * the design branch into unit M3-U4a; the sum of the per-file entries below). Whenever another track's publication
     * merges in, the map and the name are recomputed.
     */
    @Test
    void thePublisherScanFindsTodaysTwentyFiveCalls() {
        Published published = publishedTypes(PRODUCTION, mainSourceRoot());

        assertThat(published.references())
                .as("publishEvent as a method reference")
                .isEmpty();
        assertThat(published.notNew())
                .as("publishEvent arguments that are not a new expression")
                .isEmpty();
        assertThat(published.unmatched())
                .as("files whose text does not account for every publication of their bytecode")
                .isEmpty();
        assertThat(published.notDirect())
                .as("publishEvent arguments that are not, in the instructions, a direct construction (round 3)")
                .isEmpty();
        assertThat(published.types()).containsExactlyInAnyOrderElementsOf(TODAYS_EVENTS);
        String application = "gy/gov/moh/nphrl/labplatform/";
        assertThat(published.callsPerFile())
                .as("publications per source file, by path; a new publisher is added here after review of its event"
                        + " (plan M2.15)")
                .containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                        Map.entry(application + "accessioning/internal/SampleService.java", 1),
                        Map.entry(application + "alerts/internal/NotificationService.java", 1),
                        Map.entry(application + "config/internal/ReferenceReleaseLoader.java", 1),
                        Map.entry(application + "exports/internal/ExportService.java", 4),
                        // Main-application plan M4.5: one audit row per patient-level read.
                        Map.entry(application + "identity/ReadAudit.java", 1),
                        // M3.10: SessionStarted in start; SessionReaped and SessionEnded in endLocked.
                        Map.entry(application + "identity/internal/SessionService.java", 3),
                        // M3.11b: SignInRefused, inside SignInAudit's REQUIRES_NEW transaction.
                        Map.entry(application + "identity/internal/SignInAudit.java", 1),
                        // Main-application plan 5c (j): the staging transaction's (S5.10h) and the refusal
                        // transaction's (S5.10a).
                        Map.entry(application + "imports/internal/ImportService.java", 2),
                        // Main-application plan M4.16a: one record per target and run, and the jobs purge's two.
                        Map.entry(application + "jobs/internal/JobMaintenance.java", 2),
                        Map.entry(application + "qc/internal/QcEvaluationService.java", 5),
                        Map.entry(application + "results/internal/ResultService.java", 2),
                        Map.entry(application + "retention/internal/RetentionJob.java", 1),
                        Map.entry(application + "seed/internal/SyntheticSeeder.java", 1)));
    }

    @Test
    void theListenerScanFindsTodaysListenedTypes() {
        Map<String, Set<Class<?>>> listened = listenedTypes(PRODUCTION);

        assertThat(listened.get(ApplicationModuleListener.class.getName()))
                .as("@ApplicationModuleListener types; a new listener is added here after review of its event")
                .isEmpty();
        assertThat(listened.get(TransactionalEventListener.class.getName()))
                .as("@TransactionalEventListener types; a new listener is added here after review of its event")
                .containsExactlyInAnyOrder(
                        ResistancePhenotypesRecorded.class, QcRunRejectRulesAdded.class, ResultRecorded.class);
        // @TransactionalEventListener carries @EventListener, so its three types are found under it too.
        assertThat(listened.get(EventListener.class.getName()))
                .as("@EventListener types (meta included); a new event is added to TODAYS_EVENTS after review")
                .containsExactlyInAnyOrderElementsOf(TODAYS_EVENTS);
    }

    // ==== The behavioural refusal ====

    @Test
    void everyFixtureIsValid() {
        for (Class<?> record : fixtures().keySet()) {
            assertThat(construct(record, fixtures().get(record)))
                    .as(record.getName() + "'s fixture")
                    .isNull();
        }
        assertThat(stringComponents(TODAYS_EVENTS).stream()
                        .map(PublishedEventsArchitectureTest::recordOf)
                        .filter(name -> fixtures().keySet().stream()
                                .noneMatch(record -> record.getName().equals(name))))
                .as("records with a reviewed String component but no fixture: add a fixture")
                .isEmpty();
    }

    @Test
    void everyReviewedStringComponentRefusesAFreeText() {
        List<String> accepted = new ArrayList<>();
        for (String name : new TreeSet<>(STRING_COMPONENTS.keySet())) {
            Class<?> record = recordNamed(recordOf(name));
            String component = name.substring(name.lastIndexOf('.') + 1);
            Object[] arguments = withFreeText(record, fixtures().get(record), component);
            Throwable refusal = construct(record, arguments);
            if (!(refusal instanceof IllegalArgumentException)) {
                accepted.add(name);
            }
        }
        assertThat(accepted).as("components whose record accepts a free text").isEmpty();
    }

    /** The two nullable codes (round 1, finding 8). */
    @Test
    void theNullableCodesAcceptNull() {
        Object[] customPeriod = fixtures().get(ExportGenerated.class).clone();
        customPeriod[index(ExportGenerated.class, "preset")] = null;
        Object[] notCulture = fixtures().get(ExportGenerated.class).clone();
        notCulture[index(ExportGenerated.class, "cultureExport")] = false;
        notCulture[index(ExportGenerated.class, "facilityCode")] = null;

        assertThat(construct(ExportGenerated.class, customPeriod))
                .as("a custom period")
                .isNull();
        assertThat(construct(ExportGenerated.class, notCulture))
                .as("not a culture export")
                .isNull();
        assertThat(construct(ExportGenerated.class, fixtures().get(ExportGenerated.class)))
                .as("a culture export with a facility")
                .isNull();
    }

    // ==== The rule can fail ====

    @Test
    void theRuleFlagsAFreeStringComponentOfAPlantedEvent() {
        assertThat(findings(Set.of(PlantedFreeTextEvent.class)))
                .anyMatch(finding -> finding.contains("PlantedFreeTextEvent.note"));
    }

    @Test
    void theRuleFlagsAComponentTypeOutsideTheList() {
        assertThat(findings(Set.of(PlantedDecimalEvent.class)))
                .anyMatch(finding -> finding.contains("PlantedDecimalEvent.amount"));
    }

    @Test
    void theRuleFlagsAPlantedEventThatIsNoRecord() {
        assertThat(findings(Set.of(PlantedClassEvent.class))).anyMatch(finding -> finding.contains("not a record"));
    }

    /**
     * Round 2 (the reviewed list by full names): a record named {@code SampleRegistered} in another package, with a
     * {@code String priority}, is not the reviewed {@code SampleRegistered}: its component is a finding.
     */
    @Test
    void aStringComponentReviewedForOneRecordIsNotReviewedForAnotherOfTheSameName() {
        Class<?> twin = gy.gov.moh.nphrl.labplatformtest.events.twin.SampleRegistered.class;

        assertThat(findings(Set.of(twin)))
                .containsExactly(twin.getName() + ".priority: a String component not on the reviewed list");
    }

    /**
     * A transactional listener's parameter is found, published or not: the planted event is published by no one, so
     * only the listener half can find it.
     */
    @Test
    void theListenerScanFindsAPlantedTransactionalListenersEvent() {
        JavaClasses planted =
                new ClassFileImporter().importClasses(PlantedTransactionalListener.class, PlantedFreeTextEvent.class);

        Set<Class<?>> found =
                listenedTypes(planted).values().stream().flatMap(Set::stream).collect(Collectors.toSet());

        assertThat(found).containsExactly(PlantedFreeTextEvent.class);
        assertThat(findings(found)).anyMatch(finding -> finding.contains("PlantedFreeTextEvent.note"));
    }

    /** Round 2: a type named only in the annotation ({@code @EventListener(Event.class)}, no parameter) is found. */
    @Test
    void theListenerScanFindsATypeNamedOnlyInTheAnnotation() {
        JavaClasses planted =
                new ClassFileImporter().importClasses(PlantedClassesListener.class, PlantedFreeTextEvent.class);

        assertThat(listenedTypes(planted).get(EventListener.class.getName()))
                .containsExactly(PlantedFreeTextEvent.class);
    }

    // ==== The publisher half on planted publishers (round 2, finding 3: bytecode) ====

    @Test
    void thePublisherScanFindsAPlantedNewExpressionAndItsType() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.callsPerFile()).containsEntry(PLANTED_PUBLISHERS_PATH + "PublishesANew.java", 1);
        assertThat(published.types()).contains(PlantedEvent.class);
        assertThat(published.notNew()).doesNotContain(PLANTED_PUBLISHERS_PATH + "PublishesANew.java");
    }

    @Test
    void thePublisherScanRefusesAnArgumentThatIsNotANewExpression() {
        assertThat(publishedTypes(PLANTED_PUBLISHERS, testSourceRoot()).notNew())
                .contains(PLANTED_PUBLISHERS_PATH + "PublishesAVariable.java");
    }

    /** {@code publishEvent} as a method reference (round 1), read from the bytecode: refused. */
    @Test
    void thePublisherScanRefusesAMethodReference() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.callsPerFile()).containsEntry(PLANTED_PUBLISHERS_PATH + "PublishesByReference.java", 1);
        assertThat(published.references()).contains(PLANTED_PUBLISHERS_PATH + "PublishesByReference.java");
    }

    /** Round 2, finding 3: {@code publisher::<Object>publishEvent}, which the text pattern missed, is refused. */
    @Test
    void thePublisherScanRefusesAMethodReferenceWithTypeArguments() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.callsPerFile())
                .containsEntry(PLANTED_PUBLISHERS_PATH + "PublishesByTypedReference.java", 1);
        assertThat(published.references()).contains(PLANTED_PUBLISHERS_PATH + "PublishesByTypedReference.java");
    }

    /** A call that names {@code ApplicationContext} publishes too: matched by the target's type, not its name. */
    @Test
    void thePublisherScanFindsAPublicationThroughASubtypeOfThePublisher() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.callsPerFile())
                .containsEntry(PLANTED_PUBLISHERS_PATH + "PublishesThroughTheContext.java", 1);
        assertThat(published.notNew()).doesNotContain(PLANTED_PUBLISHERS_PATH + "PublishesThroughTheContext.java");
    }

    @Test
    void thePublisherScanFindsAPublicationThroughTheMulticaster() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.callsPerFile())
                .containsEntry(PLANTED_PUBLISHERS_PATH + "PublishesWithAMulticaster.java", 1);
        assertThat(published.notNew()).contains(PLANTED_PUBLISHERS_PATH + "PublishesWithAMulticaster.java");
    }

    /** A file whose text does not account for its bytecode exactly is refused (the text never decides alone). */
    @Test
    void thePublisherScanRefusesAFileWhoseTextAndBytecodeDisagree() {
        assertThat(publishedTypes(PLANTED_PUBLISHERS, testSourceRoot()).unmatched())
                .containsExactly(
                        PLANTED_PUBLISHERS_PATH + "DeclaresPublishEvent.java: 1 in the bytecode, 2 in the text");
    }

    // ==== The argument's whole expression, from the instructions (round 3) ====

    /**
     * Codex's form: {@code publishEvent(new PlantedEvent(…).toString())} publishes a {@code String}. The text sees a
     * {@code new PlantedEvent(} and accepts it; the instructions refuse it (the last one is the {@code toString} call).
     */
    @Test
    void theArgumentRefusesAConstructionFollowedByAMemberCall() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());
        String file = PLANTED_PUBLISHERS_PATH + "PublishesAConstructionThenAMemberCall.java";

        assertThat(published.notDirect()).contains(file);
        assertThat(published.notNew()).as("the text alone would accept it").doesNotContain(file);
    }

    /** A method that returns the very same object ({@code new PlantedEvent(…).same()}) is refused all the same. */
    @Test
    void theArgumentRefusesWhatAMethodOfTheConstructionReturns() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());
        String file = PLANTED_PUBLISHERS_PATH + "PublishesWhatAMethodReturns.java";

        assertThat(published.notDirect()).contains(file);
        assertThat(published.notNew()).as("the text alone would accept it").doesNotContain(file);
    }

    /** {@code flag ? new PlantedEvent(a) : new PlantedEvent(b)}: two paths join before the call; refused. */
    @Test
    void theArgumentRefusesOneOfTwoConstructions() {
        assertThat(publishedTypes(PLANTED_PUBLISHERS, testSourceRoot()).notDirect())
                .contains(PLANTED_PUBLISHERS_PATH + "PublishesOneOfTwoConstructions.java");
    }

    /** A construction assigned to a variable on the line before, then the variable: refused. */
    @Test
    void theArgumentRefusesAVariableAssignedBefore() {
        assertThat(publishedTypes(PLANTED_PUBLISHERS, testSourceRoot()).notDirect())
                .contains(PLANTED_PUBLISHERS_PATH + "PublishesAVariableAssignedBefore.java");
    }

    /**
     * {@code (Object) new PlantedEvent(…)}: an upcast is no instruction and the argument is the same object, so the
     * instructions accept it; the text refuses it (no {@code new} right after the parenthesis). Refused overall.
     */
    @Test
    void anUpcastConstructionIsTheSameObjectButTheTextRefusesIt() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());
        String file = PLANTED_PUBLISHERS_PATH + "PublishesAnUpcastConstruction.java";

        assertThat(published.notDirect()).doesNotContain(file);
        assertThat(published.notNew()).contains(file);
    }

    /**
     * The positive controls: a direct construction is accepted, whatever its arguments compute (a call, a lambda, a
     * nested construction come before the constructor call), and its type is found from the instructions.
     */
    @Test
    void theArgumentAcceptsADirectConstructionWhateverItsArgumentsCompute() {
        Published published = publishedTypes(PLANTED_PUBLISHERS, testSourceRoot());

        assertThat(published.notDirect())
                .doesNotContain(
                        PLANTED_PUBLISHERS_PATH + "PublishesANew.java",
                        PLANTED_PUBLISHERS_PATH + "PublishesAConstructionWithComputedArguments.java");
        assertThat(published.notNew())
                .doesNotContain(PLANTED_PUBLISHERS_PATH + "PublishesAConstructionWithComputedArguments.java");
        assertThat(callArguments("gy.gov.moh.nphrl.labplatformtest.events.publishers.PublishesANew"))
                .containsExactly(PlantedEvent.class.getName());
    }

    // ==== Today's listener methods (round 1, finding 3; round 2, finding 2: full names) ====

    private static final String ALERTS = "gy.gov.moh.nphrl.labplatform.alerts.internal.";
    private static final String ANALYTICS = "gy.gov.moh.nphrl.labplatform.analytics.internal.";
    private static final String AUDIT = "gy.gov.moh.nphrl.labplatform.audit.internal.";
    private static final String QC = "gy.gov.moh.nphrl.labplatform.qc.internal.";
    private static final String SEED = "gy.gov.moh.nphrl.labplatform.seed.internal.";

    /** A listener method's signature: the owner's full name, the method, the parameters' full names. */
    static String listener(String owner, String method, Class<?>... parameters) {
        return owner + "#" + method + "("
                + Arrays.stream(parameters).map(Class::getName).collect(Collectors.joining(", ")) + ")";
    }

    private static final Set<String> TRANSACTIONAL = Set.of(
            listener(ALERTS + "CreAlertListener", "on", ResistancePhenotypesRecorded.class),
            listener(ALERTS + "QcAlertListener", "on", QcRunRejectRulesAdded.class),
            listener(ANALYTICS + "RollupUpdateListener", "on", ResultRecorded.class));

    /**
     * Every listener method of today, per annotation (directly or as a meta-annotation), by full names (round 2,
     * finding 2: simple names let a second {@code AuditLog#on(ExportGenerated)} in another package pass as the first).
     * The types alone do not show a second listener of a type already listened to; this list does.
     * {@code @TransactionalEventListener} carries {@code @EventListener}, so its methods are under both.
     */
    static final Map<String, Set<String>> TODAYS_LISTENERS = Map.of(
            ApplicationModuleListener.class.getName(),
            Set.of(),
            TransactionalEventListener.class.getName(),
            TRANSACTIONAL,
            EventListener.class.getName(),
            Stream.concat(
                            TRANSACTIONAL.stream(),
                            Stream.of(
                                    listener(ANALYTICS + "ProjectionAckListener", "on", ResultRecorded.class),
                                    listener(ANALYTICS + "RollupBuilds", "onApplicationReady"),
                                    listener(
                                            ANALYTICS + "RollupBulkLoadListener",
                                            "onBulkDataLoaded",
                                            BulkDataLoaded.class),
                                    listener(QC + "QcBackfill", "onApplicationReady"),
                                    listener(
                                            QC + "QcBackfillBulkLoadListener",
                                            "onBulkDataLoaded",
                                            BulkDataLoaded.class),
                                    listener(SEED + "SyntheticSeedRunner", "onApplicationReady"),
                                    listener(AUDIT + "AuditLog", "on", SampleRegistered.class),
                                    listener(AUDIT + "AuditLog", "on", ResultRecorded.class),
                                    listener(AUDIT + "AuditLog", "on", QcMeasurementRecorded.class),
                                    listener(AUDIT + "AuditLog", "on", QcRunRejectRulesAdded.class),
                                    listener(AUDIT + "AuditLog", "on", QcRunReopened.class),
                                    listener(AUDIT + "AuditLog", "on", QcRunRejectionCleared.class),
                                    listener(AUDIT + "AuditLog", "on", QcCorrectiveActionRecorded.class),
                                    listener(AUDIT + "AuditLog", "on", NotificationAcknowledged.class),
                                    listener(AUDIT + "AuditLog", "on", ExportGenerated.class),
                                    // Main-application plan M4.5.
                                    listener(AUDIT + "AuditLog", "on", ReadAudited.class),
                                    // Main-application plan M4.16a.
                                    listener(AUDIT + "AuditLog", "on", RetentionPurged.class),
                                    listener(AUDIT + "AuditLog", "on", ReferenceReleaseLoaded.class),
                                    // M3.10: the session store's audit rows.
                                    listener(AUDIT + "AuditLog", "on", SessionStarted.class),
                                    listener(AUDIT + "AuditLog", "on", SessionEnded.class),
                                    listener(AUDIT + "AuditLog", "on", SessionReaped.class),
                                    // M3.11b: the refused sign-in's audit row.
                                    listener(AUDIT + "AuditLog", "on", SignInRefused.class),
                                    // Main-application plan 5c (j), S5.10h.
                                    listener(AUDIT + "AuditLog", "on", ImportBatchStaged.class)))
                    .collect(Collectors.toUnmodifiableSet()));

    @Test
    void theListenerMethodsAreTodaysReviewedOnes() {
        assertThat(listenerChanges(listenerMethods(PRODUCTION)))
                .as("listener methods added or removed: review what each new one receives and when it runs (a"
                        + " transactional listener's event is stored in event_publication; plan M2.15), then update"
                        + " TODAYS_LISTENERS")
                .isEmpty();
    }

    /** The control: a listener added beside today's is noticed, under each annotation it carries. */
    @Test
    void anAddedListenerIsNoticed() {
        Map<String, Set<String>> withPlanted =
                withAdded(listenerMethods(new ClassFileImporter().importClasses(PlantedTransactionalListener.class)));
        String planted = listener(PlantedTransactionalListener.class.getName(), "on", PlantedFreeTextEvent.class);

        assertThat(listenerChanges(withPlanted))
                .containsExactlyInAnyOrder(
                        "added under @TransactionalEventListener: " + planted,
                        "added under @EventListener: " + planted);
    }

    /**
     * Round 2, finding 2: two listener classes of the same simple name and signature, in different packages, are two
     * listeners; and one of them added beside today's {@code audit.internal.AuditLog#on(ExportGenerated)} is noticed.
     */
    @Test
    void twoListenersOfTheSameSimpleNameAndSignatureAreTwo() {
        String one = listener("gy.gov.moh.nphrl.labplatformtest.events.twin.one.AuditLog", "on", ExportGenerated.class);
        String two = listener("gy.gov.moh.nphrl.labplatformtest.events.twin.two.AuditLog", "on", ExportGenerated.class);
        JavaClasses twins = new ClassFileImporter().importPackages("gy.gov.moh.nphrl.labplatformtest.events.twin");

        assertThat(listenerMethods(twins).get(EventListener.class.getName())).containsExactlyInAnyOrder(one, two);
        assertThat(listenerChanges(withAdded(listenerMethods(new ClassFileImporter()
                        .importClasses(gy.gov.moh.nphrl.labplatformtest.events.twin.one.AuditLog.class)))))
                .containsExactly("added under @EventListener: " + one);
    }

    /** Today's listener methods per annotation, with {@code added}'s added to each. */
    private static Map<String, Set<String>> withAdded(Map<String, Set<String>> added) {
        Map<String, Set<String>> merged = new LinkedHashMap<>();
        listenerMethods(PRODUCTION).forEach((annotation, methods) -> merged.put(annotation, new TreeSet<>(methods)));
        added.forEach((annotation, methods) -> merged.get(annotation).addAll(methods));
        return merged;
    }

    /** Per listener annotation, the methods that carry it, directly or as a meta-annotation, by full names. */
    static Map<String, Set<String>> listenerMethods(JavaClasses classes) {
        Map<String, Set<String>> methods = new LinkedHashMap<>();
        for (Class<?> annotation : LISTENER_ANNOTATIONS) {
            Set<String> found = new TreeSet<>();
            for (JavaClass owner : classes) {
                for (JavaMethod method : owner.getMethods()) {
                    if (listens(method, annotation)) {
                        found.add(signature(method));
                    }
                }
            }
            methods.put(annotation.getName(), found);
        }
        return methods;
    }

    /**
     * Whether the method carries {@code annotation}, directly or as a meta-annotation. A bridge or synthetic method is
     * left out: javac copies a method's annotations to its bridge, which is the same listener, not a second one.
     */
    private static boolean listens(JavaMethod method, Class<?> annotation) {
        if (method.getModifiers().contains(JavaModifier.BRIDGE)
                || method.getModifiers().contains(JavaModifier.SYNTHETIC)) {
            return false;
        }
        return method.isAnnotatedWith(annotation.getName()) || method.isMetaAnnotatedWith(annotation.getName());
    }

    static String signature(JavaMethod method) {
        return method.getOwner().getName() + "#" + method.getName() + "("
                + method.getRawParameterTypes().stream().map(JavaClass::getName).collect(Collectors.joining(", "))
                + ")";
    }

    static String signature(Method method) {
        return method.getDeclaringClass().getName() + "#" + method.getName() + "("
                + Arrays.stream(method.getParameterTypes()).map(Class::getName).collect(Collectors.joining(", "))
                + ")";
    }

    /** What differs from {@link #TODAYS_LISTENERS}, one line per method added or removed under an annotation. */
    static List<String> listenerChanges(Map<String, Set<String>> found) {
        List<String> changes = new ArrayList<>();
        for (Class<?> annotation : LISTENER_ANNOTATIONS) {
            Set<String> today = TODAYS_LISTENERS.get(annotation.getName());
            Set<String> now = found.getOrDefault(annotation.getName(), Set.of());
            for (String method : new TreeSet<>(now)) {
                if (!today.contains(method)) {
                    changes.add("added under @" + annotation.getSimpleName() + ": " + method);
                }
            }
            for (String method : new TreeSet<>(today)) {
                if (!now.contains(method)) {
                    changes.add("removed under @" + annotation.getSimpleName() + ": " + method);
                }
            }
        }
        return changes;
    }

    // ==== The scan against Spring's own search, and the listeners it cannot read (round 2) ====

    /**
     * The listener methods the scan reads ({@code @EventListener}, meta included) equal those Spring itself finds:
     * every declared method of every class of the main output, loaded and asked with
     * {@code AnnotatedElementUtils.findMergedAnnotation} ({@code EventListenerMethodProcessor}'s search, which also
     * takes an annotation from an overridden declaration). A listener only Spring finds escapes the scan.
     */
    @Test
    void theListenerScanEqualsSpringsOwnSearch() {
        assertThat(listenerScanDifferences(PRODUCTION, MainOutput.classNames()))
                .as("listener methods Spring finds and the scan does not, or the reverse: make the scan read them"
                        + " (annotate the method itself; plan M2.15)")
                .isEmpty();
    }

    /** The control: a listener whose annotation is on the interface it implements is found by Spring only. */
    @Test
    void aListenerOnlySpringFindsIsNoticed() {
        JavaClasses planted = new ClassFileImporter()
                .importClasses(ListensThroughAnInterface.class, ImplementsTheListenerInterface.class);

        assertThat(listenerScanDifferences(
                        planted,
                        List.of(
                                ListensThroughAnInterface.class.getName(),
                                ImplementsTheListenerInterface.class.getName())))
                .containsExactly("found by Spring only: "
                        + listener(ImplementsTheListenerInterface.class.getName(), "on", PlantedFreeTextEvent.class));
    }

    /** One line per listener method found by Spring and not by the scan, or the reverse, over the classes named. */
    static List<String> listenerScanDifferences(JavaClasses classes, List<String> names) {
        Set<String> scan = listenerMethods(classes).get(EventListener.class.getName());
        Set<String> spring = new TreeSet<>();
        for (String name : names) {
            for (Method method : MainOutput.load(name).getDeclaredMethods()) {
                if (!method.isBridge()
                        && !method.isSynthetic()
                        && AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class) != null) {
                    spring.add(signature(method));
                }
            }
        }
        List<String> differences = new ArrayList<>();
        spring.stream()
                .filter(method -> !scan.contains(method))
                .forEach(method -> differences.add("found by Spring only: " + method));
        scan.stream()
                .filter(method -> !spring.contains(method))
                .forEach(method -> differences.add("found by the scan only: " + method));
        return differences;
    }

    /** No class implements {@code ApplicationListener}, and no method returns one (a bean of a lambda): none today. */
    @Test
    void noApplicationListenerIsImplementedOrReturned() {
        assertThat(applicationListeners(PRODUCTION))
                .as("ApplicationListener implementations and factories: the listener half does not read their events;"
                        + " review what each receives, then pin it here (plan M2.15)")
                .isEmpty();
    }

    @Test
    void anImplementedOrReturnedApplicationListenerIsNoticed() {
        JavaClasses planted =
                new ClassFileImporter().importClasses(PlantedApplicationListener.class, PlantedListenerFactory.class);

        assertThat(applicationListeners(planted))
                .containsExactlyInAnyOrder(
                        PlantedApplicationListener.class.getName(),
                        PlantedListenerFactory.class.getName() + "#listener()");
    }

    /**
     * The classes (not interfaces) that implement {@code ApplicationListener}, by the loaded type, and the methods whose
     * return type is one (a {@code @Bean} of a lambda has no class of its own), by full names.
     */
    static Set<String> applicationListeners(JavaClasses classes) {
        Set<String> found = new TreeSet<>();
        for (JavaClass type : classes) {
            if (!type.isInterface() && isA(type.getName(), ApplicationListener.class)) {
                found.add(type.getName());
            }
            for (JavaMethod method : type.getMethods()) {
                if (!method.getModifiers().contains(JavaModifier.BRIDGE)
                        && !method.getModifiers().contains(JavaModifier.SYNTHETIC)
                        && isA(method.getRawReturnType().getName(), ApplicationListener.class)) {
                    found.add(signature(method));
                }
            }
        }
        return found;
    }

    // ==== The two halves ====

    /**
     * Per listener annotation, the application types each listener method receives: its parameters, and the classes
     * named in the annotation as Spring merges it ({@code @EventListener(Event.class)}, also through
     * {@code @TransactionalEventListener}'s alias). "Application" is decided by where the class was loaded from.
     */
    static Map<String, Set<Class<?>>> listenedTypes(JavaClasses classes) {
        Map<String, Set<Class<?>>> listened = new LinkedHashMap<>();
        for (Class<?> annotation : LISTENER_ANNOTATIONS) {
            Set<Class<?>> types = new LinkedHashSet<>();
            for (JavaClass owner : classes) {
                for (JavaMethod method : owner.getMethods()) {
                    if (!listens(method, annotation)) {
                        continue;
                    }
                    for (JavaClass parameter : method.getRawParameterTypes()) {
                        if (MainOutput.isOwnCode(parameter.getName())) {
                            types.add(parameter.reflect());
                        }
                    }
                    for (Class<?> named : annotatedClasses(method)) {
                        if (MainOutput.isOwnCode(named.getName())) {
                            types.add(named);
                        }
                    }
                }
            }
            listened.put(annotation.getName(), types);
        }
        return listened;
    }

    /** The classes named in the method's merged {@code @EventListener} ({@code classes}, alias {@code value}). */
    private static List<Class<?>> annotatedClasses(JavaMethod method) {
        EventListener merged = AnnotatedElementUtils.findMergedAnnotation(method.reflect(), EventListener.class);
        return merged == null ? List.of() : List.of(merged.classes());
    }

    /**
     * What the publisher scan found: the event types, the publications per source file (by path), the files with a
     * method reference, the files with an argument that is not a {@code new} expression in the text, the files whose
     * text does not account for their bytecode, and the files with an argument that is not, in the class file's
     * instructions, a direct construction (round 3; {@link #callArguments}).
     */
    record Published(
            Set<Class<?>> types,
            Map<String, Integer> callsPerFile,
            List<String> references,
            List<String> notNew,
            List<String> unmatched,
            List<String> notDirect) {}

    /** A publication as the bytecode holds it: its class's source file, by path, and whether it is a reference. */
    record Publication(String file, boolean reference) {}

    /**
     * Every publication of {@code classes}, from their bytecode: each call and each method reference whose target is
     * {@code publishEvent} of a subtype of {@code ApplicationEventPublisher} or {@code multicastEvent} of a subtype of
     * {@code ApplicationEventMulticaster} (types by the loaded classes, not by name).
     */
    static List<Publication> publications(JavaClasses classes) {
        List<Publication> found = new ArrayList<>();
        for (JavaClass owner : classes) {
            for (JavaMethodCall call : owner.getMethodCallsFromSelf()) {
                if (publishes(call.getTargetOwner().getName(), call.getName())) {
                    found.add(new Publication(sourceFile(owner), false));
                }
            }
            for (JavaMethodReference reference : owner.getMethodReferencesFromSelf()) {
                if (publishes(reference.getTargetOwner().getName(), reference.getName())) {
                    found.add(new Publication(sourceFile(owner), true));
                }
            }
        }
        return found;
    }

    static boolean publishes(String owner, String name) {
        return (name.equals("publishEvent") && isA(owner, ApplicationEventPublisher.class))
                || (name.equals("multicastEvent") && isA(owner, ApplicationEventMulticaster.class));
    }

    /** Whether the class named {@code name} is {@code type} or a subtype of it, by the loaded classes. */
    private static boolean isA(String name, Class<?> type) {
        if (name.equals(type.getName())) {
            return true;
        }
        try {
            return type.isAssignableFrom(
                    Class.forName(name, false, PublishedEventsArchitectureTest.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError unloadable) {
            return false;
        }
    }

    /** The source file of a class, by its path under the source root (a nested class's is its outer class's file). */
    private static String sourceFile(JavaClass owner) {
        String file = owner.getSource()
                .flatMap(Source::getFileName)
                .orElseThrow(() -> new AssertionError(owner.getName() + " has no source file name in its bytecode"));
        String folder = owner.getPackageName().replace('.', '/');
        return folder.isEmpty() ? file : folder + "/" + file;
    }

    private static final Pattern PUBLISH = Pattern.compile("\\b(?:publishEvent|multicastEvent)\\s*\\(");
    private static final Pattern NEW = Pattern.compile("\\s*new\\s+([A-Za-z_$][\\w$.]*)\\s*\\(");
    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s+([\\w.]+)\\s*;");
    private static final Pattern IMPORT = Pattern.compile("\\bimport\\s+([\\w.]+)\\.(\\w+)\\s*;");

    /**
     * The publisher half: the publications of {@code classes} from their bytecode, and, for each file with a call, the
     * remainder only its text can show (see the class description): whether each argument is a {@code new} expression
     * and of which type. A file whose text holds another number of calls than its bytecode is listed as unmatched.
     */
    static Published publishedTypes(JavaClasses classes, Path sourceRoot) {
        Map<String, Integer> callsPerFile = new TreeMap<>();
        Map<String, Integer> callsInBytecode = new TreeMap<>();
        List<String> references = new ArrayList<>();
        for (Publication publication : publications(classes)) {
            callsPerFile.merge(publication.file(), 1, Integer::sum);
            if (publication.reference()) {
                references.add(publication.file());
            } else {
                callsInBytecode.merge(publication.file(), 1, Integer::sum);
            }
        }
        Set<Class<?>> types = new LinkedHashSet<>();
        List<String> notNew = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        for (Map.Entry<String, Integer> file : callsInBytecode.entrySet()) {
            String code =
                    JavaSourceLexer.lex(read(sourceRoot.resolve(file.getKey()))).code();
            Matcher publish = PUBLISH.matcher(code);
            int inText = 0;
            while (publish.find()) {
                inText++;
                Matcher created = NEW.matcher(code).region(publish.end(), code.length());
                if (!created.lookingAt()) {
                    notNew.add(file.getKey());
                    continue;
                }
                types.add(resolve(code, created.group(1)));
            }
            if (inText != file.getValue()) {
                unmatched.add(file.getKey() + ": " + file.getValue() + " in the bytecode, " + inText + " in the text");
            }
        }
        // Round 3: what is passed, read from each publishing class's own instructions.
        List<String> notDirect = new ArrayList<>();
        for (JavaClass owner : classes) {
            long calls = owner.getMethodCallsFromSelf().stream()
                    .filter(call -> publishes(call.getTargetOwner().getName(), call.getName()))
                    .count();
            if (calls == 0) {
                continue;
            }
            List<String> arguments = callArguments(owner.getName());
            if (arguments.size() != calls) {
                unmatched.add(sourceFile(owner) + ": " + calls + " publication calls recorded by ArchUnit, "
                        + arguments.size() + " in the class file's instructions");
            }
            for (String constructed : arguments) {
                if (constructed == null) {
                    notDirect.add(sourceFile(owner));
                } else {
                    types.add(MainOutput.load(constructed));
                }
            }
        }
        return new Published(types, callsPerFile, references, notNew, unmatched, notDirect);
    }

    /**
     * The argument of each publication call in the class's file, in order (code review of M2-U7, round 3), as the
     * class file's own instructions show it, read with the ASM that Spring repackages
     * ({@code org.springframework.asm}). ArchUnit records calls and their targets, not what is on the stack, so this
     * pass reads one thing more: the instruction just before the call.
     * <ul>
     *   <li><b>A direct construction</b> ({@code new X(…)} and nothing after it): the last instruction before the call
     *       is the constructor call {@code INVOKESPECIAL X.<init>}, and no label between the two is one that another
     *       path jumps to. Outside a constructor's own {@code super(…)}/{@code this(…)}, which leaves nothing on the
     *       stack, an {@code <init>} call is made on the object of a {@code new}, and the copy of that object left on
     *       top of the stack is what the call receives. Its type is {@code X}, whatever was computed in its arguments
     *       (calls, lambdas, nested constructions all come before the constructor call).
     *   <li><b>Anything after the construction</b> is the last instruction instead, and the argument is refused (a
     *       {@code null} here): a member access or call ({@code .toString()}, a method that returns the same object), a
     *       wrapping call, a downcast ({@code CHECKCAST}), a concatenation ({@code INVOKEDYNAMIC}), an array store, a
     *       variable loaded ({@code ALOAD}).
     *   <li><b>Another path joining</b> before the call (the two branches of a ternary or a switch expression meet at a
     *       label a jump goes to) is refused, though the last instruction may be a constructor call: which object
     *       arrives depends on the path. Labels only of line numbers or variable scopes are passed over.
     *   <li><b>An upcast</b> ({@code (Object) new X(…)}) is no instruction: the argument is the same object, so the
     *       instructions accept it. The text half still refuses it, as it reads only a {@code new} right after the
     *       parenthesis.
     * </ul>
     */
    static List<String> callArguments(String className) {
        byte[] bytes;
        try (InputStream in = PublishedEventsArchitectureTest.class
                .getClassLoader()
                .getResourceAsStream(className.replace('.', '/') + ".class")) {
            if (in == null) {
                return fail("the class file of " + className + " cannot be read");
            }
            bytes = in.readAllBytes();
        } catch (IOException unreadable) {
            return fail("the class file of " + className + " cannot be read");
        }
        List<String> arguments = new ArrayList<>();
        new ClassReader(bytes)
                .accept(
                        new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String descriptor, String signature, String[] exceptions) {
                                return new Instructions(arguments);
                            }
                        },
                        ClassReader.SKIP_FRAMES);
        return arguments;
    }

    /** One method's instructions and labels in order, and the labels a path jumps to; read by {@link #callArguments}. */
    private static final class Instructions extends MethodVisitor {

        private record Instruction(int opcode, String owner, String name) {}

        private final List<Object> sequence = new ArrayList<>();
        private final Set<Label> jumpedTo = new HashSet<>();
        private final List<String> arguments;

        Instructions(List<String> arguments) {
            super(SpringAsmInfo.ASM_VERSION);
            this.arguments = arguments;
        }

        private void add(int opcode) {
            sequence.add(new Instruction(opcode, null, null));
        }

        @Override
        public void visitLabel(Label label) {
            sequence.add(label);
        }

        @Override
        public void visitInsn(int opcode) {
            add(opcode);
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            add(opcode);
        }

        @Override
        public void visitVarInsn(int opcode, int varIndex) {
            add(opcode);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            add(opcode);
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            add(opcode);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            sequence.add(new Instruction(opcode, owner, name));
        }

        @Override
        public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrapMethodHandle, Object... bootstrapMethodArguments) {
            add(Opcodes.INVOKEDYNAMIC);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            jumpedTo.add(label);
            add(opcode);
        }

        @Override
        public void visitLdcInsn(Object value) {
            add(Opcodes.LDC);
        }

        @Override
        public void visitIincInsn(int varIndex, int increment) {
            add(Opcodes.IINC);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            jumpedTo.add(dflt);
            jumpedTo.addAll(List.of(labels));
            add(Opcodes.TABLESWITCH);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            jumpedTo.add(dflt);
            jumpedTo.addAll(List.of(labels));
            add(Opcodes.LOOKUPSWITCH);
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            add(Opcodes.MULTIANEWARRAY);
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            jumpedTo.add(handler);
        }

        @Override
        public void visitEnd() {
            for (int i = 0; i < sequence.size(); i++) {
                if (sequence.get(i) instanceof Instruction call
                        && call.owner() != null
                        && publishes(call.owner().replace('/', '.'), call.name())) {
                    arguments.add(constructedBefore(i));
                }
            }
        }

        /** The class constructed directly before the call at {@code call}, or null if the argument is anything else. */
        private String constructedBefore(int call) {
            for (int i = call - 1; i >= 0; i--) {
                Object item = sequence.get(i);
                if (item instanceof Label label) {
                    if (jumpedTo.contains(label)) {
                        return null; // another path joins here
                    }
                    continue;
                }
                Instruction last = (Instruction) item;
                return last.opcode() == Opcodes.INVOKESPECIAL && "<init>".equals(last.name())
                        ? last.owner().replace('/', '.')
                        : null;
            }
            return null;
        }
    }

    private static Class<?> resolve(String code, String name) {
        String qualified = name;
        if (!name.contains(".")) {
            Matcher imported = IMPORT.matcher(code);
            qualified = null;
            while (imported.find()) {
                if (imported.group(2).equals(name)) {
                    qualified = imported.group(1) + "." + name;
                }
            }
            if (qualified == null) {
                Matcher declared = PACKAGE.matcher(code);
                qualified = (declared.find() ? declared.group(1) + "." : "") + name;
            }
        }
        try {
            return Class.forName(qualified, false, PublishedEventsArchitectureTest.class.getClassLoader());
        } catch (ClassNotFoundException notFound) {
            return fail("publishEvent(new " + name + "(…)): the type " + qualified + " cannot be loaded");
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return fail("the source file of a publication cannot be read: " + file);
        }
    }

    /** The module's {@code src/main/java}. */
    static Path mainSourceRoot() {
        return NoAiServiceInMvpTest.moduleDirectory().resolve("src/main/java");
    }

    /** The module's {@code src/test/java}, for the planted publishers. */
    static Path testSourceRoot() {
        return NoAiServiceInMvpTest.moduleDirectory().resolve("src/test/java");
    }

    // ==== The rule ====

    /** What breaks the rule, one line per break; empty if every type meets it. Names are full names. */
    static List<String> findings(Set<Class<?>> types) {
        List<String> findings = new ArrayList<>();
        for (Class<?> type : types) {
            if (!type.isRecord()) {
                findings.add(type.getName() + ": not a record");
                continue;
            }
            for (RecordComponent component : type.getRecordComponents()) {
                String name = component(type, component.getName());
                Type generic = component.getGenericType();
                if (!allowed(generic)) {
                    findings.add(name + ": a component type outside the list (" + generic.getTypeName() + ")");
                } else if (holdsString(generic) && !STRING_COMPONENTS.containsKey(name)) {
                    findings.add(name + ": a String component not on the reviewed list");
                }
            }
        }
        return findings;
    }

    private static final Set<Class<?>> SCALARS = Set.of(
            UUID.class,
            boolean.class,
            Boolean.class,
            int.class,
            Integer.class,
            long.class,
            Long.class,
            Instant.class,
            LocalDate.class,
            String.class);

    /** One of the enumerated component types (round 1, finding 9). */
    static boolean allowed(Type type) {
        if (type instanceof Class<?> raw) {
            return SCALARS.contains(raw) || raw.isEnum();
        }
        if (type instanceof ParameterizedType parameterized
                && (parameterized.getRawType() == List.class || parameterized.getRawType() == Set.class)) {
            Type element = parameterized.getActualTypeArguments()[0];
            return element == UUID.class
                    || element == String.class
                    || (element instanceof Class<?> raw && raw.isEnum());
        }
        return false;
    }

    private static boolean holdsString(Type type) {
        return type == String.class
                || (type instanceof ParameterizedType parameterized
                        && parameterized.getActualTypeArguments()[0] == String.class);
    }

    private static Set<String> stringComponents(Set<Class<?>> types) {
        Set<String> names = new TreeSet<>();
        for (Class<?> type : types) {
            for (RecordComponent component : type.getRecordComponents()) {
                if (holdsString(component.getGenericType())) {
                    names.add(component(type, component.getName()));
                }
            }
        }
        return names;
    }

    /** The record's full name of a {@link #STRING_COMPONENTS} key. */
    private static String recordOf(String name) {
        return name.substring(0, name.lastIndexOf('.'));
    }

    // ==== Fixtures ====

    /**
     * A valid instance's arguments, per record with a reviewed String component (each valid in every other respect), and
     * per record that implements {@code shared.AuditedEvent}, with or without a String component:
     * {@code AuditActorRuleTest} (main-application plan M4.5) requires one for each and reads its
     * {@code systemAllowed()} from it.
     */
    static Map<Class<?>, Object[]> fixtures() {
        Map<Class<?>, Object[]> fixtures = new HashMap<>();
        fixtures.put(
                SampleRegistered.class,
                new Object[] {id(), id(), id(), id(), true, "ROUTINE", Instant.EPOCH, id(), Instant.EPOCH});
        // cultureExport = true, so that the facility rule cannot be what refuses a free facilityCode.
        fixtures.put(ExportGenerated.class, new Object[] {
            id(),
            id(),
            "csv",
            "30d",
            LocalDate.of(2026, 11, 1),
            LocalDate.of(2026, 11, 30),
            10L,
            id(),
            Instant.EPOCH,
            true,
            "NARH"
        });
        fixtures.put(
                QcRunRejectRulesAdded.class, new Object[] {id(), id(), id(), List.of("1-3s"), QcEventOrigin.ENTRY});
        fixtures.put(
                QcRunRejectionCleared.class,
                new Object[] {id(), id(), id(), QcRunRejectionCleared.REJECTED, "ACCEPTED", QcEventOrigin.ENTRY});
        fixtures.put(
                ResistancePhenotypesRecorded.class,
                new Object[] {id(), id(), id(), id(), List.of("CRE"), Instant.EPOCH});
        fixtures.put(
                ResultRecorded.class,
                new Object[] {id(), id(), id(), id(), id(), 1, List.of("HIGH"), Instant.EPOCH, id(), Instant.EPOCH});
        fixtures.put(BulkDataLoaded.class, new Object[] {"seed"});
        // Main-application plan M4.5 (Codex round 3, finding 5): an AuditedEvent with no String component.
        fixtures.put(NotificationAcknowledged.class, new Object[] {id(), id(), id(), id(), Instant.EPOCH});
        // M4.5: a list read with both String components set, so that each can be replaced by a free text.
        fixtures.put(ReadAudited.class, new Object[] {
            id(),
            Instant.EPOCH,
            id(),
            ReadKind.RESULTS_LISTED,
            id(),
            null,
            50,
            null,
            "glucose",
            "ENTERED",
            LocalDate.of(2026, 11, 1),
            LocalDate.of(2026, 11, 30),
            ReadPage.FIRST
        });
        // Main-application plan, stage 6, M6.1.
        fixtures.put(ReferenceReleaseLoaded.class, new Object[] {
            id(),
            Instant.EPOCH,
            id(),
            ReferenceKind.MARKERS,
            ApprovingRole.BIOINFORMATICS_OFFICER,
            1,
            0,
            0,
            0,
            LocalDate.of(2026, 12, 21),
            false,
            "0".repeat(64)
        });
        // Main-application plan S5.10h: a refused load, so that both String components are set and each can be replaced
        // by a free text.
        fixtures.put(ImportBatchStaged.class, new Object[] {
            id(), Instant.EPOCH, id(), id(), id(), "glucose", ImportStageOutcome.REFUSED, "SAME_FILE", 0, 0, 0, 0
        });
        // M4.16a: a system event (AuditActorRuleTest builds one per RetentionSource value itself).
        fixtures.put(
                RetentionPurged.class,
                new Object[] {id(), Instant.EPOCH, "projection-acks", Instant.EPOCH, 0L, RetentionSource.RETENTION});
        // Main-application plan M3.10: the session store's audited events (no String component). SessionStarted and
        // SessionEnded are a person's events; SessionReaped is a system event (AuditActorRuleTest's reviewed list).
        fixtures.put(SessionStarted.class, new Object[] {id(), id(), id(), SessionMethod.LOCAL, Instant.EPOCH});
        fixtures.put(SessionEnded.class, new Object[] {id(), id(), id(), SessionEndReason.SIGNED_OUT, Instant.EPOCH});
        fixtures.put(SessionReaped.class, new Object[] {id(), id(), id(), SessionEndReason.IDLE, Instant.EPOCH});
        // M3.11b: a refused sign-in names its account (a person's event, never a system one).
        fixtures.put(SignInRefused.class, new Object[] {id(), id(), SignInRefusalReason.WRONG_PASSWORD, Instant.EPOCH});
        return fixtures;
    }

    private static UUID id() {
        return UUID.randomUUID();
    }

    private static Class<?> recordNamed(String name) {
        return TODAYS_EVENTS.stream()
                .filter(type -> type.getName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no published event named " + name));
    }

    private static int index(Class<?> record, String component) {
        RecordComponent[] components = record.getRecordComponents();
        for (int i = 0; i < components.length; i++) {
            if (components[i].getName().equals(component)) {
                return i;
            }
        }
        throw new AssertionError(record.getName() + " has no component " + component);
    }

    /** The fixture with {@code component} replaced by {@link #FREE_TEXT}, or a list of it for a list component. */
    private static Object[] withFreeText(Class<?> record, Object[] fixture, String component) {
        assertThat(fixture).as(record.getName() + ": add a fixture").isNotNull();
        Object[] arguments = fixture.clone();
        int at = index(record, component);
        arguments[at] = arguments[at] instanceof List<?> ? List.of(FREE_TEXT) : FREE_TEXT;
        return arguments;
    }

    /** What the canonical constructor throws for {@code arguments}, or null if it accepts them. */
    private static Throwable construct(Class<?> record, Object[] arguments) {
        Class<?>[] types = Stream.of(record.getRecordComponents())
                .map(RecordComponent::getType)
                .toArray(Class<?>[]::new);
        try {
            Constructor<?> canonical = record.getDeclaredConstructor(types);
            canonical.newInstance(arguments);
            return null;
        } catch (InvocationTargetException refused) {
            return refused.getCause();
        } catch (ReflectiveOperationException unusable) {
            throw new AssertionError(record.getName() + "'s canonical constructor", unusable);
        }
    }

    // ==== Planted classes (test only; never published, never beans) ====

    /** An event with a free text component. */
    record PlantedFreeTextEvent(UUID eventId, String note) {}

    /** An event with a decimal component. */
    record PlantedDecimalEvent(UUID eventId, BigDecimal amount) {}

    /** An event that is no record. */
    static final class PlantedClassEvent {}

    /** A transactional listener of a planted event that no one publishes. */
    static final class PlantedTransactionalListener {

        @TransactionalEventListener
        void on(PlantedFreeTextEvent event) {}
    }

    /** A listener that names its event in the annotation and takes no parameter (round 2). */
    static final class PlantedClassesListener {

        @EventListener(PlantedFreeTextEvent.class)
        void on() {}
    }

    /** A listener annotation on an interface method; Spring takes it for the implementing method too (round 2). */
    interface ListensThroughAnInterface {

        @EventListener
        void on(PlantedFreeTextEvent event);
    }

    /** Implements the annotated interface method without an annotation of its own: only Spring's search finds it. */
    static final class ImplementsTheListenerInterface implements ListensThroughAnInterface {

        @Override
        public void on(PlantedFreeTextEvent event) {}
    }

    /** An {@code ApplicationListener} implemented as a class (round 2). */
    static final class PlantedApplicationListener implements ApplicationListener<ApplicationEvent> {

        @Override
        public void onApplicationEvent(ApplicationEvent event) {}
    }

    /** A method that returns an {@code ApplicationListener}, as a {@code @Bean} of a lambda would (round 2). */
    static final class PlantedListenerFactory {

        ApplicationListener<ApplicationEvent> listener() {
            return event -> {};
        }
    }
}
