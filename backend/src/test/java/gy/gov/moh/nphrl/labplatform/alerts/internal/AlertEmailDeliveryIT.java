package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobRunnerWithHandlers;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobsTestClock;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import java.sql.Types;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The delivery guarantee for alert emails, end to end through the producers (main-application plan M2.11; plan section
 * 5, "Delivery guarantee for alert emails"): processing is at least once, every attempt of one email carries the same
 * idempotency key {@code alert-email/<notification id>}, and a provider that deduplicates by that key delivers it once.
 * No production change.
 *
 * <p><b>What is real and what is a double.</b> Real: the QC entry API, the production listener and
 * {@link QcAlertHandler} (which commits the notifications and their jobs), the {@code job} table, the queue
 * ({@code JdbcJobQueue}: claim, lease, fencing, retry and failure) and the {@code JobRunner} code, the
 * {@link AlertEmailJobHandler} class with the real notification repository and recipient lookup, the logging email
 * adapter, and the {@code jobs} health contributor. Doubles: {@link ProviderStandIn}, the email provider (it passes each
 * attempt it accepts to the real logging adapter, then keeps one delivery per idempotency key, and can be scripted to
 * crash, time out, lose the acknowledgement, refuse or hold an attempt); the process stopping, which is a
 * {@link SimulatedCrash} (an {@code Error}, which the runner hands on out of its batch after the handler's transaction
 * completed, so the job's completion is never written: the job stays claimed until its lease lapses, exactly as after a
 * crash between the handler and the completion transaction); and time, the queue's {@link JobsTestClock} (M2.8), the
 * only time that moves here.
 *
 * <p><b>Runners.</b> Each drain builds a {@code JobRunner} of its own over the context's queue, mapper, transaction
 * manager and settings, with a handler over the stand-in ({@code JobRunnerWithHandlers}): a fresh runner stands for a
 * restarted process, and two at once for two workers. No test bean is added, so this class shares the isolation
 * context: every test starts with an empty queue and the clock at {@link JobsTestClock#FIXED}, and no context is
 * closed or restarted.
 *
 * <p><b>How this differs from the plan, said plainly.</b> M2.11 asked for test beans in a context of their own (a
 * deduplicating sender and a hook that stops a runner between the handler and the completion transaction). This class
 * uses plain instances in the shared context instead, because a second {@code @Primary} email sender beside
 * {@code AlertEmailProbe}'s would make the sender's injection ambiguous. And its crash is an {@code Error} thrown inside
 * the sender, so the handler's transaction is ROLLED BACK where the plan's hook would have let it COMMIT. The two give
 * the same result only because {@link AlertEmailJobHandler} writes nothing: that is pinned by
 * {@link #theHandlerWritesNothingSoACrashInsideItsTransactionEqualsOneAfterItsCommit}. A handler that writes needs the
 * real hook, which stops the runner after the handler's transaction has committed and before the completion.
 */
@ExtendWith(OutputCaptureExtension.class)
class AlertEmailDeliveryIT extends AlertsSupport {

    /** Shaped like a patient code (synthetic): a poison payload carries it, and it must never reach the log. */
    static final String POISON_MARKER = "P-6K3M9R";

    /**
     * Free text beside {@link #POISON_MARKER} in the same payload values. The log's scrubber replaces a patient-code
     * shape in every line, so the absence of {@link #POISON_MARKER} alone would hold even if the reader's message (which
     * quotes the value it could not read) reached the log; this text has no identifier shape, so its absence is the
     * one that shows the message stayed out (the marker registry's lesson, Amendment 14, correction 2).
     */
    static final String POISON_FREE_TEXT = "unreadable-on-purpose marker of the delivery test";

    /** The value the poison payload holds in both of its fields: whichever the reader fails on, it quotes both parts. */
    static final String POISON_VALUE = POISON_MARKER + " " + POISON_FREE_TEXT;

    /** The job runner's logger, by name: the class is package-private in another package. */
    static final String JOB_RUNNER_LOGGER = "gy.gov.moh.nphrl.labplatform.jobs.internal.JobRunner";

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private AlertRecipients alertRecipients;

    @Autowired
    @Qualifier(AlertEmailProbe.LOGGING_SENDER)
    private EmailSender loggingAdapter;

    @Autowired
    private HealthContributorRegistry healthContributors;

    @Autowired
    private ApplicationContext context;

    // ---- crash before sending ----

    /**
     * The plan's case: a QC rejection commits its notifications and their jobs, and no worker runs (as if the process
     * stopped right after). A runner built afterwards over the same database, standing for the restarted process,
     * drains completely and sends each email once (the loss of the MVP, where the email went with the process, is
     * gone).
     */
    @Test
    void crashBeforeSendingTheRestartedRunnerSendsEachEmailOnce(CapturedOutput output) throws Exception {
        UUID run = enteredRejection();
        List<UUID> notifications = notificationIdsOf(run);
        assertThat(notifications).hasSizeGreaterThanOrEqualTo(2);
        for (UUID notification : notifications) {
            assertThat(state(notification)).isEqualTo(new JobState("QUEUED", 0, null, null));
        }
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        int start = output.getAll().length();

        assertThat(drain(provider)).as("the restarted runner claims every job").isEqualTo(notifications.size());

        for (UUID notification : notifications) {
            String key = keyOf(notification);
            assertThat(provider.handedOver(key)).as("handed over once").hasSize(1);
            assertThat(provider.delivered(key))
                    .as("delivered once, under its key")
                    .isTrue();
            assertThat(loggedLines(output, start, key)).as("logged once").isOne();
            assertThat(state(notification)).isEqualTo(new JobState("DONE", 1, null, null));
        }
        assertNothingPending();
    }

    /**
     * The other crash before the send: a worker claims the job and stops before handing the email over. The job stays
     * claimed; nothing is sent while its lease runs; once the lease has lapsed, another runner claims it again and the
     * email goes once.
     */
    @Test
    void aWorkerThatStopsAfterTheClaimAndBeforeTheSendIsReplacedOnceItsLeaseLapses(CapturedOutput output)
            throws Exception {
        UUID run = enteredRejection();
        UUID notification = notificationIdsOf(run).getFirst();
        String key = keyOf(notification);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.script(key, Step.CRASH_BEFORE_ACCEPTING);
        int start = output.getAll().length();

        // Batches of one: only the scripted job is claimed when the process stops.
        Throwable stopped = catchThrowable(() -> drain(provider, 1));

        assertThat(stopped).as("the process stopped").isSameAs(provider.lastCrash());
        assertThat(state(notification)).as("still claimed").isEqualTo(new JobState("RUNNING", 1, null, null));
        assertThat(provider.accepted(key)).as("nothing reached the provider").isEmpty();
        drain(provider); // the other jobs are sent; this one's lease still runs
        assertThat(state(notification))
                .as("not claimed again during its lease")
                .isEqualTo(new JobState("RUNNING", 1, null, null));
        assertThat(provider.handedOver(key)).hasSize(1);

        jobsClock.advance(JobRunnerWithHandlers.lease(context).plusSeconds(1));
        drain(provider);

        assertThat(provider.accepted(key))
                .as("accepted once, under its key")
                .singleElement()
                .satisfies(message -> assertThat(message.idempotencyKey()).isEqualTo(key));
        assertThat(provider.deliveries(key)).hasSize(1);
        assertThat(loggedLines(output, start, key)).isOne();
        assertThat(state(notification)).isEqualTo(new JobState("DONE", 2, null, null));
        assertNothingPending();
    }

    // ---- acknowledgement loss ----

    /**
     * The provider accepts the email and the acknowledgement is lost (a time-out): the attempt fails, the job is
     * deferred 30 seconds, and after the clock has moved 30 seconds the email goes again with the same key; the
     * provider delivers it once; the job ends {@code DONE} with no error.
     */
    @Test
    void anAcknowledgementLossIsRetriedUnderTheSameKeyAndDeliveredOnce(CapturedOutput output) throws Exception {
        UUID run = enteredRejection();
        UUID notification = notificationIdsOf(run).getFirst();
        String key = keyOf(notification);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.script(key, Step.ACCEPT_THEN_LOSE_ACKNOWLEDGEMENT);
        int start = output.getAll().length();

        drain(provider);

        assertDeferredRetriesOnly(List.of(notification));
        assertThat(state(notification).lastError()).isEqualTo(AcknowledgementLost.class.getSimpleName());
        jobsClock.advance(FIRST_RETRY_DELAY.minusSeconds(1));
        assertThat(drain(provider)).as("not due before 30 seconds").isZero();
        jobsClock.advance(Duration.ofSeconds(1));
        assertThat(drain(provider)).as("due after 30 seconds").isOne();

        List<EmailMessage> accepted = provider.accepted(key);
        assertThat(accepted).as("accepted twice").hasSize(2);
        assertThat(accepted)
                .as("both attempts carry the same key and the same email")
                .allSatisfy(message -> assertThat(message.idempotencyKey()).isEqualTo(key));
        assertThat(accepted.get(1)).isEqualTo(accepted.get(0));
        assertThat(provider.deliveries(key))
                .as("the same key, so the provider delivered it once")
                .hasSize(1);
        assertThat(provider.handedOverCount())
                .as("one more attempt than emails: only this one went twice")
                .isEqualTo(notificationIdsOf(run).size() + 1);
        assertThat(loggedLines(output, start, key))
                .as("the adapter logs each accepted attempt")
                .isEqualTo(2);
        assertThat(state(notification)).isEqualTo(new JobState("DONE", 2, null, null));
        assertNothingPending();
    }

    // ---- crash after acceptance ----

    /**
     * The provider accepts the email, then the worker stops before the completion transaction: the job stays claimed.
     * After the clock has moved past the lease, a complete drain claims it again and sends again with the same key; the
     * provider delivers once; the logging adapter logs twice (the stated limit of an adapter without deduplication).
     */
    @Test
    void aCrashAfterAcceptanceIsReclaimedAfterTheLeaseDeliveredOnceAndLoggedTwice(CapturedOutput output)
            throws Exception {
        UUID run = enteredRejection();
        UUID notification = notificationIdsOf(run).getFirst();
        String key = keyOf(notification);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.script(key, Step.ACCEPT_THEN_CRASH);
        int start = output.getAll().length();

        // Batches of one: only the scripted job is claimed when the process stops.
        Throwable stopped = catchThrowable(() -> drain(provider, 1));

        assertThat(stopped).as("the process stopped after acceptance").isSameAs(provider.lastCrash());
        assertThat(provider.accepted(key)).hasSize(1);
        assertThat(state(notification))
                .as("the completion was never written")
                .isEqualTo(new JobState("RUNNING", 1, null, null));
        drain(provider); // the other jobs are sent; this one's lease still runs
        assertThat(provider.handedOver(key))
                .as("not sent again during the lease")
                .hasSize(1);

        jobsClock.advance(JobRunnerWithHandlers.lease(context).plusSeconds(1));
        drain(provider);

        List<EmailMessage> accepted = provider.accepted(key);
        assertThat(accepted).as("sent again after the lease").hasSize(2);
        assertThat(accepted)
                .allSatisfy(message -> assertThat(message.idempotencyKey()).isEqualTo(key));
        assertThat(accepted.get(1)).as("the same email").isEqualTo(accepted.get(0));
        assertThat(provider.deliveries(key))
                .as("the same key, so the provider delivered it once")
                .hasSize(1);
        assertThat(loggedLines(output, start, key))
                .as("the logging adapter logs twice")
                .isEqualTo(2);
        assertThat(state(notification)).isEqualTo(new JobState("DONE", 2, null, null));
        assertNothingPending();
    }

    // ---- a lease that expires while the handler still runs ----

    /**
     * Worker A claims a job and is held inside the send; the clock moves past the lease; worker B claims the job again
     * and finishes it. When A resumes, its send reaches the provider under the same key (delivered once), and its
     * completion is fenced: the lease is no longer A's, so its outcome is discarded and B's stands.
     */
    @Test
    void aLeaseThatExpiresWhileTheHandlerRunsLetsASecondWorkerFinishAndFencesTheFirst(CapturedOutput output)
            throws Exception {
        UUID run = enteredRejection();
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.holdTheNextAttempt();
        int start = output.getAll().length();
        ExecutorService workerA = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> a = workerA.submit(() -> drain(provider, 1));
            assertThat(provider.held.await(30, TimeUnit.SECONDS))
                    .as("worker A is inside the send")
                    .isTrue();
            String key = provider.heldKey;
            UUID notification = UUID.fromString(key.substring("alert-email/".length()));
            UUID job = state(notification).id();

            jobsClock.advance(JobRunnerWithHandlers.lease(context).plusSeconds(1));
            int claimedByB = drain(provider);

            assertThat(claimedByB)
                    .as("B claims the expired job and the rest")
                    .isEqualTo(notificationIdsOf(run).size());
            assertThat(state(notification)).as("B finished it").isEqualTo(new JobState("DONE", 2, null, null));

            provider.release.countDown();
            assertThat(a.get(60, TimeUnit.SECONDS)).as("A claimed one job").isOne();

            assertThat(provider.handedOver(key))
                    .as("A's and B's attempts, under the same key")
                    .hasSize(2);
            assertThat(provider.deliveries(key)).as("delivered once").hasSize(1);
            assertThat(provider.handedOverCount())
                    .isEqualTo(notificationIdsOf(run).size() + 1);
            assertThat(state(notification)).as("B's outcome stands").isEqualTo(new JobState("DONE", 2, null, null));
            assertThat(output.getAll().substring(start))
                    .as("A's completion was fenced")
                    .contains("Job " + job + " (" + AlertEmailJobHandler.KIND + "): lease lost, completion discarded");
            assertNothingPending();
        } finally {
            provider.release.countDown();
            workerA.shutdownNow();
        }
    }

    // ---- two workers ----

    /**
     * Two workers at once never share a job: worker A holds the job it claimed inside the send; worker B, draining
     * meanwhile at the same time, claims every other due job and not A's (its lease still runs). In the end every email
     * was handed over exactly once.
     */
    @Test
    void twoWorkersNeverShareAJob() throws Exception {
        String thirdRecipient = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        ExecutorService workerA = Executors.newSingleThreadExecutor();
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        try {
            UUID run = enteredRejection();
            List<UUID> notifications = notificationIdsOf(run);
            assertThat(notifications).as("more jobs than one worker holds").hasSizeGreaterThanOrEqualTo(3);
            provider.holdTheNextAttempt();

            Future<Integer> a = workerA.submit(() -> drain(provider, 1));
            assertThat(provider.held.await(30, TimeUnit.SECONDS))
                    .as("worker A is inside the send")
                    .isTrue();
            String heldKey = provider.heldKey;

            int claimedByB = drain(provider);

            assertThat(claimedByB).as("B claims every job but A's").isEqualTo(notifications.size() - 1);
            assertThat(provider.handedOver(heldKey))
                    .as("A's job was not handed over by B")
                    .hasSize(1);
            provider.release.countDown();
            assertThat(a.get(60, TimeUnit.SECONDS))
                    .as("A claimed exactly its one job")
                    .isOne();

            for (UUID notification : notifications) {
                assertThat(provider.handedOver(keyOf(notification)))
                        .as("each email once")
                        .hasSize(1);
                assertThat(state(notification)).isEqualTo(new JobState("DONE", 1, null, null));
            }
            assertNothingPending();
        } finally {
            provider.release.countDown();
            workerA.shutdownNow();
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                    .param("username", thirdRecipient)
                    .update();
            identityLookup.evictAll();
        }
    }

    // ---- repeated failure, the attempt limit and the health contributor ----

    /**
     * A provider that always fails: the clock is moved through each back-off (30 seconds, 2 minutes, 10 minutes, 1
     * hour) with a complete drain after each, and one second before each due time a drain attempts nothing. The job is
     * {@code FAILED} after the maximum attempts, each attempt made exactly once and under the same key, and the
     * {@code jobs} health contributor, {@code UP} before, reports {@code DOWN}.
     */
    @Test
    void repeatedFailureEndsFailedAtTheAttemptLimitEachAttemptOnceAndTheJobsHealthIsDown() throws Exception {
        assertThat(jobsHealth()).as("before").isEqualTo(Status.UP);
        UUID run = enteredRejection();
        UUID notification = notificationIdsOf(run).getFirst();
        String key = keyOf(notification);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.always(key, Step.REFUSE_TEMPORARILY);

        driveThroughEveryBackOff(provider, List.of(notification));

        int max = JobRunnerWithHandlers.maxAttempts(context);
        assertThat(provider.handedOver(key))
                .as("each attempt once, under the same key")
                .hasSize(max)
                .allSatisfy(message -> assertThat(message.idempotencyKey()).isEqualTo(key));
        assertThat(provider.delivered(key)).isFalse();
        assertThat(state(notification))
                .isEqualTo(new JobState("FAILED", max, ProviderTimedOut.class.getSimpleName(), null));
        assertThat(jobsHealth()).as("a job failed within 24 hours").isEqualTo(Status.DOWN);
    }

    /**
     * STAGE 9 (stage 9's email adapter, early privacy read of M2.9, note 4): today the handler cannot tell a permanent
     * rejection by the provider (an address refused for good) from a temporary one (a time-out): both throw, and both
     * are retried on the same back-off to the attempt limit, then {@code FAILED}. This pins that behaviour, which is not
     * changed here; the stage 9 adapter decides whether a permanent rejection should end the job at once, and changes
     * this test with it.
     */
    @Test
    void untilStage9APermanentProviderRejectionIsRetriedToTheLimitLikeATemporaryOne() throws Exception {
        UUID run = enteredRejection();
        List<UUID> notifications = notificationIdsOf(run);
        UUID permanent = notifications.get(0);
        UUID temporary = notifications.get(1);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        provider.always(keyOf(permanent), Step.REFUSE_PERMANENTLY);
        provider.always(keyOf(temporary), Step.REFUSE_TEMPORARILY);

        driveThroughEveryBackOff(provider, List.of(permanent, temporary));

        int max = JobRunnerWithHandlers.maxAttempts(context);
        assertThat(provider.handedOver(keyOf(permanent)))
                .as("the permanent rejection, retried")
                .hasSize(max);
        assertThat(provider.handedOver(keyOf(temporary)))
                .as("the temporary one, the same")
                .hasSize(max);
        assertThat(state(permanent))
                .isEqualTo(new JobState("FAILED", max, ProviderRejectedPermanently.class.getSimpleName(), null));
        assertThat(state(temporary))
                .isEqualTo(new JobState("FAILED", max, ProviderTimedOut.class.getSimpleName(), null));
    }

    // ---- a poison payload ----

    /**
     * A payload that cannot be read into the handler's record (here ids that are no UUID: {@link #POISON_VALUE}, a
     * patient-code-shaped value and free text): every attempt fails before the handler, so nothing is sent; it is
     * retried on the same back-off to the limit and then {@code FAILED}, with a class name as its only code, and nothing
     * of the payload reaches the log or the row's error. The free text's absence is the proof (the scrubber would hide
     * the other part anyway), in a window anchored on the runner's own line for the last attempt. What keeps the text
     * out is the runner itself, not the appender's protections: its line for each attempt, read from its own events as
     * logged, carries a class name as its code and no throwable (so no reader's message that quotes the value).
     */
    @Test
    void aPoisonPayloadIsRetriedToTheLimitWithoutASendAndWithoutItsContentInTheLog(CapturedOutput output)
            throws Exception {
        UUID poison = plantPoisonJob();
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);
        int start = output.getAll().length();

        int max = JobRunnerWithHandlers.maxAttempts(context);
        // The runner's own events, as logged (before the appender's protections): none may carry a throwable, whose
        // message (the reader's, quoting the value it could not read) would otherwise be what keeps the text out.
        Logger runnerLogger = (Logger) LoggerFactory.getLogger(JOB_RUNNER_LOGGER);
        ListAppender<ILoggingEvent> runnerEvents = new ListAppender<>();
        runnerEvents.start();
        runnerLogger.addAppender(runnerEvents);
        try {
            for (int attempt = 1; attempt <= max; attempt++) {
                assertThat(drain(provider)).as("attempt %s", attempt).isOne();
                if (attempt < max) {
                    waitOutBackOff(provider, attempt);
                }
            }
        } finally {
            runnerLogger.detachAppender(runnerEvents);
            runnerEvents.stop();
        }

        assertThat(provider.handedOverCount())
                .as("nothing was handed to the provider")
                .isZero();
        String row = jdbc.sql("""
                        SELECT status || ' ' || attempts || ' ' || coalesce(last_error, '') FROM job WHERE id = :id
                        """).param("id", poison).query(String.class).single();
        assertThat(row).startsWith("FAILED " + max + " ");
        String code = row.substring(("FAILED " + max + " ").length());
        assertThat(code.matches("[A-Z][A-Za-z0-9]*")).as("a simple class name").isTrue();
        assertThat(code.contains(POISON_MARKER)).isFalse();
        assertThat(code.contains(POISON_FREE_TEXT)).isFalse();
        String lastLine = "Job " + poison + " (" + AlertEmailJobHandler.KIND + ") attempt " + max + " failed (" + code
                + "); given up";
        List<ILoggingEvent> forThisJob = List.copyOf(runnerEvents.list).stream()
                .filter(event -> event.getFormattedMessage().startsWith("Job " + poison + " "))
                .toList();
        assertThat(forThisJob)
                .as("one runner line per attempt, each without a throwable")
                .hasSize(max)
                .allSatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getThrowableProxy())
                            .as("a throwable on the line")
                            .isNull();
                    assertThat(event.getArgumentArray())
                            .as("a throwable among the arguments")
                            .noneMatch(argument -> argument instanceof Throwable);
                    assertThat(event.getFormattedMessage().contains(POISON_FREE_TEXT))
                            .as("the payload's free text in the line")
                            .isFalse();
                });
        assertThat(forThisJob.getLast().getFormattedMessage()).isEqualTo(lastLine);
        String logged = output.getAll().substring(start);
        // The window is anchored on the runner's own line for the last attempt (an application line: the library
        // floor refuses no line of it, so "something was logged" is not what proves the capture).
        assertThat(logged.contains(lastLine))
                .as("the runner's line for the last attempt is in the window")
                .isTrue();
        // Booleans, so that a failure message never repeats the captured output.
        assertThat(logged.contains(POISON_FREE_TEXT))
                .as("the payload's free text in the log")
                .isFalse();
        assertThat(logged.contains(POISON_MARKER))
                .as("the payload's patient-code-shaped value in the log")
                .isFalse();
    }

    /**
     * The poison payload's free text has no identifier shape (the application's scrubber leaves it as it is), so its
     * absence from the log keeps its meaning; the patient-code-shaped value does have that shape.
     */
    @Test
    void thePoisonFreeTextHasNoIdentifierShapeSoNoScrubberCanChangeIt() {
        assertThat(IdentifierScrubber.scrub(POISON_FREE_TEXT).equals(POISON_FREE_TEXT))
                .as("the scrubber leaves the free text as it is")
                .isTrue();
        assertThat(IdentifierScrubber.scrub(POISON_MARKER)).isEqualTo(IdentifierScrubber.PATIENT_CODE);
    }

    // ---- the handler writes nothing (the crash cases above rely on it) ----

    /**
     * The crash cases throw inside the handler's transaction, which then rolls back; the plan's hook would stop the
     * runner after that transaction committed. The two are the same only while the handler writes nothing. Pinned in two
     * ways, each covering what the other cannot:
     *
     * <ol>
     *   <li><b>Through the real runner, a successful job</b> (a read-write transaction, as in production): the rows the
     *       handler's code paths reach are unchanged afterwards: the notification it loads (every column, its version
     *       included, so a JPA change that was flushed shows), its alert, the recipient's account and grants (which the
     *       recipient lookup reads), and the audit rows naming the notification (an acknowledgement would add one). The
     *       {@code job} row itself is the runner's and is not checked here.
     *   <li><b>The handler called inside a READ ONLY transaction</b> (its own task scope and permission, as the runner
     *       opens it): it completes and sends. PostgreSQL refuses every insert, update and delete in such a
     *       transaction, on any table, so a native write would fail the call. (A JPA change would not fail there,
     *       because a read-only transaction does not flush; case 1 covers that.)
     * </ol>
     *
     * <p>Not covered: a write to another table through JPA alone; a handler that writes must get the real hook instead.
     */
    @Test
    void theHandlerWritesNothingSoACrashInsideItsTransactionEqualsOneAfterItsCommit() throws Exception {
        UUID run = enteredRejection();
        UUID notification = notificationIdsOf(run).getFirst();
        List<String> before = rowsTheHandlerReaches(notification);
        ProviderStandIn provider = new ProviderStandIn(loggingAdapter);

        drain(provider);

        assertThat(state(notification)).isEqualTo(new JobState("DONE", 1, null, null));
        assertThat(rowsTheHandlerReaches(notification))
                .as("the notification, its alert, the recipient's account and grants, the audit rows: unchanged")
                .isEqualTo(before);

        // 2. A second notification of the same alert (its job was drained above), its email sent once more by a
        // direct call in a read-only transaction.
        UUID other = notificationIdsOf(run).get(1);
        int handedOverBefore = provider.handedOver(keyOf(other)).size();
        AlertEmailPayload payload = jdbc.sql("""
                        SELECT payload::text FROM job WHERE kind = :kind AND payload ->> 'notificationId' = :id
                        """)
                .param("kind", AlertEmailJobHandler.KIND)
                .param("id", other.toString())
                .query((rows, n) -> jsonMapper.readValue(rows.getString(1), AlertEmailPayload.class))
                .single();
        AlertEmailJobHandler handler = new AlertEmailJobHandler(notificationRepository, alertRecipients, provider);
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        JobOutcome outcome = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                AlertEmailJobHandler.SCOPE_REASON,
                AlertEmailJobHandler.TASK_PERMISSIONS,
                () -> readOnly.execute(status -> handler.handle(payload)));

        assertThat(outcome).as("completed in a read-only transaction").isEqualTo(JobOutcome.done());
        assertThat(provider.handedOver(keyOf(other))).as("and it did send").hasSize(handedOverBefore + 1);
    }

    /**
     * A digest of each row the handler's code paths reach, for {@code notification}: never the values themselves, so
     * that a failure message holds no row.
     */
    private List<String> rowsTheHandlerReaches(UUID notification) {
        UUID recipient = jdbc.sql("SELECT recipient_user_id FROM notification WHERE id = :id")
                .param("id", notification)
                .query(UUID.class)
                .single();
        return List.of(
                digest("SELECT row_to_json(n)::text FROM notification n WHERE n.id = :id", notification),
                digest("""
                        SELECT row_to_json(a)::text FROM alert_event a
                          JOIN notification n ON n.alert_event_id = a.id WHERE n.id = :id
                        """, notification),
                digest("SELECT row_to_json(u)::text FROM app_user u WHERE u.id = :id", recipient),
                digest("""
                        SELECT coalesce(string_agg(row_to_json(g)::text, ',' ORDER BY g.id), '')
                          FROM user_department_role g WHERE g.user_id = :id
                        """, recipient),
                digest("SELECT count(*)::text FROM audit_event WHERE entity_id = :id", notification),
                digest("SELECT count(*)::text FROM notification WHERE recipient_user_id = :id", recipient));
    }

    private String digest(String sql, UUID id) {
        return jdbc.sql("SELECT md5((" + sql + "))")
                .param("id", id)
                .query(String.class)
                .single();
    }

    // ---- the provider stand-in ----

    /** What the provider does with one attempt. */
    enum Step {
        ACCEPT,
        /** The process stops before the email reaches the provider. */
        CRASH_BEFORE_ACCEPTING,
        /** The provider accepts; the acknowledgement is lost (a time-out). */
        ACCEPT_THEN_LOSE_ACKNOWLEDGEMENT,
        /** The provider accepts; the process stops before the job's completion. */
        ACCEPT_THEN_CRASH,
        /** A temporary refusal (a time-out before acceptance). */
        REFUSE_TEMPORARILY,
        /** A permanent refusal (for example an address refused for good). */
        REFUSE_PERMANENTLY
    }

    /**
     * The email provider, a test double: it records every attempt handed over, passes every attempt it accepts to the
     * real logging adapter (which logs it, as an adapter without deduplication does), and delivers each idempotency key
     * once. Scripted per key: a queue of steps, then a step for every later attempt; and it can hold the next attempt
     * of any key until released.
     */
    static final class ProviderStandIn implements EmailSender {

        private final EmailSender loggingAdapter;
        private final Map<String, Queue<Step>> scripts = new ConcurrentHashMap<>();
        private final Map<String, Step> always = new ConcurrentHashMap<>();
        private final List<EmailMessage> handedOver = new CopyOnWriteArrayList<>();
        private final List<EmailMessage> accepted = new CopyOnWriteArrayList<>();
        private final Map<String, EmailMessage> delivered = new ConcurrentHashMap<>();
        private final List<EmailMessage> deliveries = new CopyOnWriteArrayList<>();
        private final List<SimulatedCrash> crashes = new CopyOnWriteArrayList<>();
        private final AtomicBoolean holdNext = new AtomicBoolean();
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile String heldKey;

        ProviderStandIn(EmailSender loggingAdapter) {
            this.loggingAdapter = loggingAdapter;
        }

        void script(String key, Step... steps) {
            scripts.put(key, new ArrayDeque<>(List.of(steps)));
        }

        void always(String key, Step step) {
            always.put(key, step);
        }

        void holdTheNextAttempt() {
            holdNext.set(true);
        }

        @Override
        public void send(EmailMessage message) {
            String key = message.idempotencyKey();
            handedOver.add(message);
            if (holdNext.compareAndSet(true, false)) {
                heldKey = key;
                held.countDown();
                try {
                    if (!release.await(60, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The held attempt was not released (test only).");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while held (test only).");
                }
            }
            Queue<Step> script = scripts.get(key);
            Step polled = script == null ? null : script.poll();
            Step step = polled != null ? polled : always.getOrDefault(key, Step.ACCEPT);
            switch (step) {
                case CRASH_BEFORE_ACCEPTING -> throw crash();
                case REFUSE_TEMPORARILY -> throw new ProviderTimedOut();
                case REFUSE_PERMANENTLY -> throw new ProviderRejectedPermanently();
                default -> {}
            }
            loggingAdapter.send(message);
            accepted.add(message);
            if (delivered.putIfAbsent(key, message) == null) {
                deliveries.add(message);
            }
            if (step == Step.ACCEPT_THEN_LOSE_ACKNOWLEDGEMENT) {
                throw new AcknowledgementLost();
            }
            if (step == Step.ACCEPT_THEN_CRASH) {
                throw crash();
            }
        }

        private SimulatedCrash crash() {
            SimulatedCrash crash = new SimulatedCrash();
            crashes.add(crash);
            return crash;
        }

        List<EmailMessage> handedOver(String key) {
            return handedOver.stream()
                    .filter(m -> m.idempotencyKey().equals(key))
                    .toList();
        }

        int handedOverCount() {
            return handedOver.size();
        }

        List<EmailMessage> accepted(String key) {
            return accepted.stream().filter(m -> m.idempotencyKey().equals(key)).toList();
        }

        boolean delivered(String key) {
            return delivered.containsKey(key);
        }

        /** The deliveries the provider made under {@code key}: one, as it deduplicates by key. */
        List<EmailMessage> deliveries(String key) {
            return deliveries.stream()
                    .filter(m -> m.idempotencyKey().equals(key))
                    .toList();
        }

        SimulatedCrash lastCrash() {
            return crashes.isEmpty() ? null : crashes.getLast();
        }
    }

    /** The process stopping (test only): an {@code Error}, which the runner hands on out of its batch. */
    static final class SimulatedCrash extends Error {
        SimulatedCrash() {
            super("the worker process stopped (test only)", null, false, false);
        }
    }

    /** A lost acknowledgement: the provider accepted, the answer never came (test only). */
    static final class AcknowledgementLost extends RuntimeException {
        AcknowledgementLost() {
            super("acknowledgement lost (test only)", null, false, false);
        }
    }

    /** A temporary refusal: a time-out before acceptance (test only). */
    static final class ProviderTimedOut extends RuntimeException {
        ProviderTimedOut() {
            super("provider timed out (test only)", null, false, false);
        }
    }

    /** A permanent refusal (test only). */
    static final class ProviderRejectedPermanently extends RuntimeException {
        ProviderRejectedPermanently() {
            super("provider rejected the email for good (test only)", null, false, false);
        }
    }

    // ---- helpers ----

    /** Status, attempts, last error and outcome code of a notification's job, and the job's id. */
    record JobState(String status, int attempts, String lastError, String outcomeCode, UUID id) {

        JobState(String status, int attempts, String lastError, String outcomeCode) {
            this(status, attempts, lastError, outcomeCode, null);
        }

        /** Equal when everything but the id is equal (the id is read, not expected). */
        @Override
        public boolean equals(Object other) {
            return other instanceof JobState that
                    && status.equals(that.status)
                    && attempts == that.attempts
                    && java.util.Objects.equals(lastError, that.lastError)
                    && java.util.Objects.equals(outcomeCode, that.outcomeCode);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(status, attempts, lastError, outcomeCode);
        }

        @Override
        public String toString() {
            return status + " after " + attempts + " attempt(s), error " + lastError + ", outcome " + outcomeCode;
        }
    }

    private JobState state(UUID notification) {
        return jdbc.sql("""
                        SELECT id, status, attempts, last_error, outcome_code FROM job
                         WHERE kind = :kind AND payload ->> 'notificationId' = :notification
                        """)
                .param("kind", AlertEmailJobHandler.KIND)
                .param("notification", notification.toString())
                .query((rows, n) -> new JobState(
                        rows.getString("status"),
                        rows.getInt("attempts"),
                        rows.getString("last_error"),
                        rows.getString("outcome_code"),
                        rows.getObject("id", UUID.class)))
                .single();
    }

    /** A QC rejection (1-3s) entered through the real API, its delivery (notifications and jobs) committed. */
    private UUID enteredRejection() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104)));
        assertThat(awaitDeliveries(run)).isOne();
        return run;
    }

    private static String keyOf(UUID notification) {
        return "alert-email/" + notification;
    }

    /** A complete drain by a new runner over a handler whose email port is {@code provider}. */
    private int drain(ProviderStandIn provider) {
        return drain(provider, EMAIL_DRAIN_BATCH);
    }

    private int drain(ProviderStandIn provider, int batchSize) {
        AlertEmailJobHandler handler = new AlertEmailJobHandler(notificationRepository, alertRecipients, provider);
        return JobRunnerWithHandlers.drainAllDue(context, List.<JobHandler<?>>of(handler), batchSize);
    }

    /**
     * Attempt after attempt up to the limit, for jobs that fail every time: a complete drain claims exactly them; then,
     * before the last, one second before the back-off is over a drain claims nothing, and at its end the next attempt
     * is due.
     */
    private void driveThroughEveryBackOff(ProviderStandIn provider, List<UUID> failing) {
        int max = JobRunnerWithHandlers.maxAttempts(context);
        for (int attempt = 1; attempt <= max; attempt++) {
            int claimed = drain(provider);
            if (attempt == 1) {
                assertThat(claimed).as("attempt 1 claims every job").isGreaterThanOrEqualTo(failing.size());
            } else {
                assertThat(claimed)
                        .as("attempt %s claims the failing jobs only", attempt)
                        .isEqualTo(failing.size());
            }
            for (UUID notification : failing) {
                assertThat(provider.handedOver(keyOf(notification)))
                        .as("attempt %s made exactly once", attempt)
                        .hasSize(attempt);
                assertThat(state(notification).attempts()).isEqualTo(attempt);
                assertThat(state(notification).status()).isEqualTo(attempt < max ? "QUEUED" : "FAILED");
            }
            if (attempt < max) {
                waitOutBackOff(provider, attempt);
            }
        }
    }

    /** One second before the back-off after {@code attempt} is over, nothing is due; then the clock reaches it. */
    private void waitOutBackOff(ProviderStandIn provider, int attempt) {
        Duration backOff = JobRunnerWithHandlers.backoff(attempt);
        jobsClock.advance(backOff.minusSeconds(1));
        assertThat(drain(provider))
                .as("nothing due before the back-off after attempt %s", attempt)
                .isZero();
        jobsClock.advance(Duration.ofSeconds(1));
    }

    /** {@code jobs} health contributor's status. */
    private Status jobsHealth() {
        return ((HealthIndicator) healthContributors.getContributor("jobs"))
                .health()
                .getStatus();
    }

    /** Lines the logging adapter wrote for {@code key} since {@code start}. */
    private static long loggedLines(CapturedOutput output, int start, String key) {
        return output.getAll()
                .substring(start)
                .lines()
                .filter(line -> line.contains("Alert email to ") && line.contains("| key " + key))
                .count();
    }

    /**
     * A due {@code alert-email} job of Haem/Chem whose payload cannot be read into {@link AlertEmailPayload} (a
     * notification id that is no UUID), planted by plain SQL as a faulty producer would leave it.
     */
    private UUID plantPoisonJob() {
        UUID id = UuidV7.next();
        String payload =
                jsonMapper.writeValueAsString(Map.of("notificationId", POISON_VALUE, "recipientUserId", POISON_VALUE));
        OffsetDateTime now = JobsTestClock.FIXED.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, dedupe_key, status, attempts, run_after,
                                         created_at)
                        VALUES (:id, :department, :kind, CAST(:payload AS jsonb), :dedupeKey, 'QUEUED', 0, :now, :now)
                        """)
                .param("id", id)
                .param("department", HAEM_CHEM)
                .param("kind", AlertEmailJobHandler.KIND)
                .param("payload", payload)
                .param("dedupeKey", null, Types.VARCHAR)
                .param("now", now)
                .update();
        return id;
    }
}
