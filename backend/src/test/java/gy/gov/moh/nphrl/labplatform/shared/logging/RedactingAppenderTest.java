package gy.gov.moh.nphrl.labplatform.shared.logging;

import static gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.PATIENT_CODE;
import static gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.leakValues;
import static gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.leaky;
import static gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.sql;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggerContextVO;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.Context;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.FilterReply;
import ch.qos.logback.core.status.Status;
import gy.gov.moh.nphrl.labplatform.shared.logging.RedactionHarness.Talkative;
import gy.gov.moh.nphrl.labplatform.shared.logging.SafeTextTest.Captured;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;
import org.slf4j.helpers.BasicMarkerFactory;

/**
 * {@link RedactingAppender} with a list appender behind it (plan M2.6a): what it hands on has no throwable message and
 * no argument object, and keeps everything else of the original. All values are synthetic.
 */
class RedactingAppenderTest {

    private static final String WITHHELD = RedactedThrowableProxy.MESSAGE_WITHHELD;

    private final ListAppender<ILoggingEvent> behind = new ListAppender<>();
    private final RedactionHarness harness = new RedactionHarness(behind);

    @AfterEach
    void close() {
        harness.close();
    }

    private ILoggingEvent handedOn() {
        assertThat(behind.list).hasSize(1);
        return behind.list.getFirst();
    }

    /** Every proxy of the chain (causes and suppressed, depth first), each once. */
    private static List<IThrowableProxy> chain(IThrowableProxy top) {
        List<IThrowableProxy> all = new ArrayList<>();
        Set<IThrowableProxy> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(top, all, seen);
        return all;
    }

    private static void collect(IThrowableProxy proxy, List<IThrowableProxy> all, Set<IThrowableProxy> seen) {
        if (proxy == null || !seen.add(proxy)) {
            return;
        }
        all.add(proxy);
        if (proxy.getSuppressed() != null) {
            for (IThrowableProxy suppressed : proxy.getSuppressed()) {
                collect(suppressed, all, seen);
            }
        }
        collect(proxy.getCause(), all, seen);
    }

    @Test
    void aCauseAndASuppressedThrowableAreHandedOnWithoutTheirMessages() {
        IllegalStateException top = leaky("top");
        IllegalArgumentException cause = new IllegalArgumentException("cause " + leakValues());
        top.initCause(cause);
        UnsupportedOperationException suppressed = new UnsupportedOperationException("suppressed " + leakValues());
        top.addSuppressed(suppressed);

        harness.logger.error("failed", top);

        IThrowableProxy original = harness.lastOriginal().getThrowableProxy();
        IThrowableProxy copy = handedOn().getThrowableProxy();
        List<IThrowableProxy> originalChain = chain(original);
        List<IThrowableProxy> copyChain = chain(copy);
        assertThat(copyChain).hasSize(3).hasSameSizeAs(originalChain);
        for (int i = 0; i < copyChain.size(); i++) {
            IThrowableProxy redacted = copyChain.get(i);
            IThrowableProxy source = originalChain.get(i);
            assertThat(redacted).isInstanceOf(RedactedThrowableProxy.class);
            assertThat(redacted.getMessage()).isEqualTo(WITHHELD);
            assertThat(redacted.getOverridingMessage()).isNull();
            assertThat(redacted.getClassName()).isEqualTo(source.getClassName());
            assertThat(redacted.getStackTraceElementProxyArray())
                    .containsExactly(source.getStackTraceElementProxyArray());
            assertThat(redacted.getCommonFrames()).isEqualTo(source.getCommonFrames());
            assertThat(redacted.isCyclic()).isEqualTo(source.isCyclic());
        }
        assertThat(copyChain)
                .extracting(IThrowableProxy::getClassName)
                .containsExactly(
                        IllegalStateException.class.getName(),
                        UnsupportedOperationException.class.getName(),
                        IllegalArgumentException.class.getName());
        // Not vacuous: the originals do carry the values, and the cause has common frames.
        assertThat(originalChain).allSatisfy(p -> assertThat(p.getMessage()).contains(PATIENT_CODE));
        assertThat(original.getCause().getCommonFrames()).isPositive();
        assertThat(copy.getCause().getCommonFrames())
                .isEqualTo(original.getCause().getCommonFrames());
    }

    @Test
    void aCyclicCauseChainEnds() {
        IllegalStateException first = leaky("first");
        IllegalArgumentException second = new IllegalArgumentException("second " + leakValues());
        first.initCause(second);
        second.initCause(first);

        harness.logger.error("cyclic", first);

        IThrowableProxy copy = handedOn().getThrowableProxy();
        List<IThrowableProxy> walked = new ArrayList<>();
        for (IThrowableProxy p = copy; p != null && walked.size() < 10; p = p.getCause()) {
            walked.add(p);
        }
        assertThat(walked).hasSize(3);
        assertThat(walked).extracting(IThrowableProxy::getMessage).containsOnly(WITHHELD);
        assertThat(walked.getLast().isCyclic()).isTrue();
        assertThat(walked.getLast().getClassName()).isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    void aCustomProxyThatLeadsBackToItselfEnds() {
        SelfCaused custom = new SelfCaused();

        IThrowableProxy copy = RedactedThrowableProxy.of(custom);

        assertThat(copy.getMessage()).isEqualTo(WITHHELD);
        assertThat(copy.isCyclic()).isFalse();
        assertThat(copy.getCause()).isNotNull();
        assertThat(copy.getCause().isCyclic()).isTrue();
        assertThat(copy.getCause().getCause()).isNull();
        assertThat(copy.getCause().getSuppressed()).isEmpty();
        assertThat(copy.getSuppressed()).hasSize(1);
        assertThat(copy.getSuppressed()[0].isCyclic()).isTrue();
    }

    @Test
    void aThrowableWhoseToStringHoldsTheValuesHasNoOverridingMessage() {
        harness.logger.error("talkative", new Talkative());

        // Not vacuous: logback's own proxy carries the toString() as overriding message.
        assertThat(harness.lastOriginal().getThrowableProxy().getOverridingMessage())
                .contains(PATIENT_CODE);
        IThrowableProxy copy = handedOn().getThrowableProxy();
        assertThat(copy.getOverridingMessage()).isNull();
        assertThat(copy.getMessage()).isEqualTo(WITHHELD);
        assertThat(copy.getClassName()).isEqualTo(Talkative.class.getName());
    }

    @Test
    void anSqlExceptionWithAValidStateKeepsTheState() {
        harness.logger.error("insert failed", sql("23505"));

        assertThat(handedOn().getThrowableProxy().getMessage()).isEqualTo("[message withheld; SQLSTATE 23505]");
    }

    @Test
    void anSqlExceptionAsACauseKeepsItsState() {
        IllegalStateException top = new IllegalStateException("wrapper " + leakValues(), sql("40P01"));

        harness.logger.error("failed", top);

        IThrowableProxy copy = handedOn().getThrowableProxy();
        assertThat(copy.getMessage()).isEqualTo(WITHHELD);
        assertThat(copy.getCause().getMessage()).isEqualTo("[message withheld; SQLSTATE 40P01]");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"235050", "2350", "23 05", "23a05", "2350\n", "P-7F3"})
    void anSqlExceptionWithAnyOtherStateHasNoState(String state) {
        harness.logger.error("insert failed", sql(state));

        assertThat(handedOn().getThrowableProxy().getMessage()).isEqualTo(WITHHELD);
    }

    @Test
    void anSqlExceptionInsideACustomProxyHasNoState() {
        // Only logback's own ThrowableProxy gives access to the throwable; any other proxy gets the plain text.
        ThrowableProxy real = new ThrowableProxy(sql("23505"));
        IThrowableProxy custom = new Delegating(real);

        assertThat(RedactedThrowableProxy.of(custom).getMessage()).isEqualTo(WITHHELD);
        assertThat(RedactedThrowableProxy.of(real).getMessage()).isEqualTo("[message withheld; SQLSTATE 23505]");
    }

    @Test
    void aThrowableAsLastArgumentIsAttachedAndRedacted() {
        harness.logger.warn("count {}", 3, leaky("last"));

        ILoggingEvent copy = handedOn();
        assertThat(copy.getFormattedMessage()).isEqualTo("count 3");
        assertThat(copy.getThrowableProxy().getMessage()).isEqualTo(WITHHELD);
        assertThat(copy.getArgumentArray()).isNull();
    }

    @Test
    void aThrowableUnderAPlaceholderInTheMiddleIsItsClassName() {
        harness.logger.warn("before {} after {}", leaky("middle"), "x");

        ILoggingEvent copy = handedOn();
        assertThat(copy.getFormattedMessage())
                .isEqualTo("before " + IllegalStateException.class.getName() + " after x");
        assertThat(copy.getMessage()).isEqualTo(copy.getFormattedMessage());
        assertThat(copy.getThrowableProxy()).isNull();
        assertThat(copy.getArgumentArray()).isNull();
    }

    @Test
    void aThrowableInTheMiddleAndOneAsLastArgument() {
        harness.logger.error("before {} after", leaky("middle"), new IllegalArgumentException("last " + leakValues()));

        ILoggingEvent copy = handedOn();
        assertThat(copy.getFormattedMessage()).isEqualTo("before " + IllegalStateException.class.getName() + " after");
        assertThat(copy.getThrowableProxy().getClassName()).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(copy.getThrowableProxy().getMessage()).isEqualTo(WITHHELD);
    }

    @Test
    void aThrowingToStringAmongTheArgumentsNeverRunsAndPrintsNothing() {
        SafeTextTest.Throwing throwing = new SafeTextTest.Throwing();
        SafeTextTest.CALLS.set(0);

        Captured captured = Captured.during(() -> harness.logger.info("value {} and {}", throwing, 5));

        ILoggingEvent copy = handedOn();
        assertThat(copy.getFormattedMessage())
                .isEqualTo("value Throwing@" + Integer.toHexString(System.identityHashCode(throwing)) + " and 5");
        assertThat(SafeTextTest.CALLS).hasValue(0);
        MarkerAssertions.lacks(captured.out(), SyntheticMarkers.LEAK_VALUES);
        MarkerAssertions.lacks(captured.err(), SyntheticMarkers.LEAK_VALUES);
        assertThat(captured.out() + captured.err()).doesNotContain("SLF4J(E)");
    }

    /**
     * Finding 1 of the privacy review of M2-U2a and of the code review, round 1, through the appender: an argument whose
     * identifier-shaped value stands where the {@value SafeText#MAX_CHARS}-character budget falls, at every offset, is
     * handed on as {@link SafeText#TOO_LONG} alone: nothing of the argument, no run of four characters of the value.
     */
    @Test
    void aValueAcrossTheArgumentsBudgetLeavesNothingOfTheArgumentAtEveryOffset() {
        List<String> wrong = new ArrayList<>();
        for (SyntheticMarkers.Marker shape : SafeTextTest.SHAPES) {
            for (int k = 1; k < SafeTextTest.lengthOf(shape); k++) {
                behind.list.clear();
                harness.logger.warn("record {}", SafeTextTest.acrossTheCut(SafeTextTest.Placement.ARGUMENT, shape, k));

                String message = handedOn().getFormattedMessage();
                String where = shape.name() + ", offset " + k;
                try {
                    MarkerAssertions.lacksFragments(message, shape, 4);
                } catch (AssertionError fragments) {
                    wrong.add(where + ": " + fragments.getMessage());
                    continue;
                }
                if (!message.equals(
                        "record " + SafeTextTest.expectedAcrossTheCut(SafeTextTest.Placement.ARGUMENT, shape, k))) {
                    wrong.add(where + ": something of the argument is handed on");
                }
            }
        }
        assertThat(wrong)
                .as("values and offsets where the handed-on message is wrong")
                .isEmpty();
    }

    @Test
    void keyValuePairsCarrySafeText() {
        IllegalStateException value = leaky("kvp");

        harness.logger
                .atWarn()
                .addKeyValue("failure", value)
                .addKeyValue("count", 2)
                .log("with pairs");

        List<KeyValuePair> pairs = handedOn().getKeyValuePairs();
        assertThat(pairs).hasSize(2);
        assertThat(pairs.get(0).key).isEqualTo("failure");
        assertThat(pairs.get(0).value).isEqualTo(IllegalStateException.class.getName());
        assertThat(pairs.get(1).key).isEqualTo("count");
        assertThat(pairs.get(1).value).isEqualTo("2");
        assertThat(harness.lastOriginal().getKeyValuePairs().get(0).value).isSameAs(value);
    }

    @Test
    @SuppressWarnings("deprecation") // getMdc() and getMarker() are part of the interface the copy must honour
    void levelLoggerThreadTimeMdcAndMarkersAreTheOriginals() throws InterruptedException {
        Marker marker = new BasicMarkerFactory().getMarker("AUDIT");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(
                () -> {
                    try {
                        harness.context.getMDCAdapter().put("requestId", "req-1");
                        harness.logger.atInfo().addMarker(marker).log("hello {}", "world");
                    } catch (Throwable e) {
                        failure.set(e);
                    }
                },
                "redaction-test-thread");
        thread.start();
        thread.join();
        assertThat(failure.get()).isNull();

        ILoggingEvent original = harness.lastOriginal();
        ILoggingEvent copy = handedOn();
        assertThat(copy).isInstanceOf(RedactedEvent.class);
        assertThat(copy.getLevel()).isEqualTo(Level.INFO).isEqualTo(original.getLevel());
        assertThat(copy.getLoggerName()).isEqualTo("gy.test.redaction").isEqualTo(original.getLoggerName());
        assertThat(copy.getThreadName()).isEqualTo("redaction-test-thread").isEqualTo(original.getThreadName());
        assertThat(copy.getTimeStamp()).isEqualTo(original.getTimeStamp());
        assertThat(copy.getNanoseconds()).isEqualTo(original.getNanoseconds());
        assertThat(copy.getInstant()).isEqualTo(original.getInstant());
        assertThat(copy.getSequenceNumber()).isEqualTo(original.getSequenceNumber());
        assertThat(copy.getMDCPropertyMap())
                .containsExactlyEntriesOf(Map.of("requestId", "req-1"))
                .isEqualTo(original.getMDCPropertyMap())
                .isNotSameAs(original.getMDCPropertyMap());
        assertThat(copy.getMdc()).isEqualTo(copy.getMDCPropertyMap());
        assertThat(copy.getMarkerList()).containsExactly(marker);
        assertThat(copy.getMarker()).isSameAs(marker);
        assertThat(copy.getLoggerContextVO()).isSameAs(original.getLoggerContextVO());
        assertThat(copy.getFormattedMessage()).isEqualTo("hello world");
    }

    @Test
    void callerDataIsTheOriginals() {
        // Caller data is worked out on first use, on the logging thread, as a synchronous layout does.
        List<StackTraceElement[]> seen = new ArrayList<>();
        ListAppender<ILoggingEvent> askingForCallerData = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                seen.add(event.getCallerData());
            }
        };
        askingForCallerData.setContext(harness.context);
        askingForCallerData.start();
        harness.redacting.addAppender(askingForCallerData);

        harness.logger.info("caller");

        assertThat(seen).hasSize(1);
        assertThat(seen.getFirst()).isNotEmpty();
        assertThat(seen.getFirst()[0].getMethodName()).isEqualTo("callerDataIsTheOriginals");
        assertThat(seen.getFirst()[0].getClassName()).isEqualTo(RedactingAppenderTest.class.getName());
        assertThat(handedOn().hasCallerData()).isTrue();
        assertThat(harness.lastOriginal().getCallerData()).isSameAs(seen.getFirst());
        // Correction 2: after the hand-on the copy no longer holds the original, and still returns this caller data.
        assertThat(handedOn().getCallerData()).isSameAs(seen.getFirst());
    }

    @Test
    void prepareForDeferredProcessingDoesNotReachTheOriginal() {
        Counting original = new Counting(harness);

        harness.redacting.doAppend(original);
        handedOn().prepareForDeferredProcessing();

        assertThat(original.formatted).isZero();
        assertThat(original.prepared).isZero();
        assertThat(handedOn().getFormattedMessage()).isEqualTo("counted 1");
    }

    @Test
    void aCopyThatFailsHandsOnTheMinimalEventAndNothingLeavesDoAppend() {
        LoggingEvent original =
                new LoggingEvent("fqcn", harness.logger, Level.ERROR, "record {}", null, new Object[] {leakValues()}) {
                    @Override
                    public IThrowableProxy getThrowableProxy() {
                        return new Delegating(new ThrowableProxy(leaky("failing"))) {
                            @Override
                            public String getClassName() {
                                throw new IllegalStateException("class name " + leakValues());
                            }
                        };
                    }
                };

        Captured captured = Captured.during(
                () -> assertThatCode(() -> harness.redacting.doAppend(original)).doesNotThrowAnyException());

        ILoggingEvent fallback = handedOn();
        assertThat(fallback.getLoggerName()).isEqualTo("gy.test.redaction");
        assertThat(fallback.getLevel()).isEqualTo(Level.ERROR);
        assertThat(fallback.getMessage()).isEqualTo(RedactedEvent.REDACTION_FAILED);
        assertThat(fallback.getFormattedMessage()).isEqualTo(RedactedEvent.REDACTION_FAILED);
        assertThat(fallback.getThrowableProxy()).isNull();
        assertThat(fallback.getArgumentArray()).isNull();
        assertThat(fallback.getKeyValuePairs()).isNull();
        assertThat(fallback.getMarkerList()).isNull();
        assertThat(fallback.getMDCPropertyMap()).isEmpty();
        assertThat(fallback.getCallerData()).isEmpty();
        assertThat(fallback.getLoggerContextVO().getName()).isEqualTo("redaction-test");
        assertNothingOf(fallback, original.getArgumentArray());
        assertThat(captured.out() + captured.err()).doesNotContain(PATIENT_CODE);
        MarkerAssertions.lacks(captured.out() + captured.err(), SyntheticMarkers.LEAK_NOTE);
        // The status list names the failure's class only.
        assertThat(harness.context.getStatusManager().getCopyOfStatusList())
                .anySatisfy(s -> assertThat(s.getMessage()).contains("redaction failed"))
                .allSatisfy(s -> assertThat(s.getMessage()).doesNotContain(PATIENT_CODE));
    }

    @Test
    void anAttachedAppenderThatThrowsDoesNotLeaveDoAppend() {
        // Correction 2: a BARE appender (logback's AppenderBase catches its own failures and records them itself).
        harness.redacting.addAppender(new BareThrowingAppender());

        assertThatCode(() -> harness.logger.error("x", leaky("y"))).doesNotThrowAnyException();

        // The status our appender records names the exception's class, holds no value, and has NO throwable.
        assertThat(harness.context.getStatusManager().getCopyOfStatusList())
                .anySatisfy(status -> {
                    assertThat(status.getMessage()).contains(IllegalStateException.class.getName());
                    assertThat(status.getThrowable()).isNull();
                })
                .allSatisfy(status -> {
                    assertThat(status.getThrowable()).isNull();
                    MarkerAssertions.lacks(status.getMessage(), SyntheticMarkers.LEAK_VALUES);
                });
    }

    @Test
    void aStoppedAppenderHandsOnNothingAndStopsItsAppenders() {
        harness.redacting.stop();

        harness.logger.info("after stop");

        assertThat(behind.list).isEmpty();
        assertThat(behind.isStarted()).isFalse();
        assertThat(harness.redacting.iteratorForAppenders().hasNext()).isFalse();
    }

    /**
     * The acceptance criterion: no handed-on event exposes, through any method of {@code ILoggingEvent} or of its
     * proxies, a throwable's message or an object of the original's argument array.
     */
    @Test
    void noMethodOfTheHandedOnEventExposesAMessageOrAnArgument() {
        IllegalStateException top = leaky("top");
        top.initCause(new Talkative());
        top.addSuppressed(sql("23505"));
        Object argument = new Object() {
            @Override
            public String toString() {
                return "argument";
            }
        };
        List<Object> listArgument = new ArrayList<>(List.of(leaky("in list")));

        harness.logger
                .atError()
                .addKeyValue("k", leaky("kvp"))
                .setMessage("one {} two {} three {}")
                .addArgument(argument)
                .addArgument(listArgument)
                .addArgument(leaky("middle"))
                .setCause(top)
                .log();

        Object[] originalArguments = harness.lastOriginal().getArgumentArray();
        assertThat(originalArguments).hasSize(3);
        assertNothingOf(handedOn(), originalArguments);
    }

    // ---- Correction 2 ----

    @Test
    void anAttachedAppenderThatLogsToTheSameLoggerLeavesOnlyTheOuterEventBehind() {
        ListAppender<ILoggingEvent> loggingAgain = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                harness.logger.warn("inner {}", leakValues());
            }
        };
        loggingAgain.setContext(harness.context);
        loggingAgain.start();
        harness.redacting.addAppender(loggingAgain);

        assertThatCode(() -> harness.logger.info("outer")).doesNotThrowAnyException();

        assertThat(behind.list).hasSize(1);
        assertThat(behind.list.getFirst().getFormattedMessage()).isEqualTo("outer");
        // Not vacuous: the inner event was logged (its original reached the sibling list on the same logger).
        assertThat(harness.originals.list).hasSize(2);
    }

    @Test
    void valuesTwoLevelsDownAreWithheldAtEachLevel() {
        IllegalStateException top = leaky("top");
        IllegalArgumentException cause = new IllegalArgumentException("cause " + leakValues());
        cause.addSuppressed(new UnsupportedOperationException("suppressed of the cause " + leakValues()));
        top.initCause(cause);
        UnsupportedOperationException suppressed = new UnsupportedOperationException("suppressed " + leakValues());
        suppressed.initCause(new ArithmeticException("cause of the suppressed " + leakValues()));
        top.addSuppressed(suppressed);

        harness.logger.error("two levels", top);

        List<IThrowableProxy> copied = chain(handedOn().getThrowableProxy());
        assertThat(copied).hasSize(5);
        assertThat(copied).extracting(IThrowableProxy::getMessage).containsOnly(WITHHELD);
        assertThat(copied).extracting(IThrowableProxy::getOverridingMessage).containsOnlyNulls();
        assertThat(chain(harness.lastOriginal().getThrowableProxy()))
                .allSatisfy(p -> assertThat(p.getMessage()).contains(PATIENT_CODE));
    }

    @Test
    void aCauseChainOfAHundredEndsAtLevelSixtyFour() {
        Throwable chain = new IllegalStateException("level 100 " + leakValues());
        for (int level = 99; level >= 1; level--) {
            chain = new IllegalStateException("level " + level + " " + leakValues(), chain);
        }
        Throwable top = chain;

        assertThatCode(() -> harness.logger.error("deep", top)).doesNotThrowAnyException();

        List<IThrowableProxy> levels = new ArrayList<>();
        for (IThrowableProxy p = handedOn().getThrowableProxy(); p != null; p = p.getCause()) {
            levels.add(p);
        }
        assertThat(levels).hasSize(RedactedThrowableProxy.MAX_LEVELS);
        assertThat(levels.subList(0, 63))
                .extracting(IThrowableProxy::getMessage)
                .containsOnly(WITHHELD);
        IThrowableProxy last = levels.getLast();
        assertThat(last.getMessage()).isEqualTo(RedactedThrowableProxy.BEYOND_BOUND);
        assertThat(last.getCause()).isNull();
        assertThat(last.getSuppressed()).isEmpty();
        assertThat(last.getClassName()).isEqualTo(IllegalStateException.class.getName());
        assertThat(last.getStackTraceElementProxyArray()).isNotEmpty();
    }

    @Test
    void aProxyGraphThatSharesNodesIsCopiedWithinTheProxyBound() {
        SharedNode top = SharedNode.graph(30);
        LoggingEvent original = new LoggingEvent("fqcn", harness.logger, Level.ERROR, "shared nodes", null, null) {
            @Override
            public IThrowableProxy getThrowableProxy() {
                return top;
            }
        };

        assertThatCode(() -> harness.redacting.doAppend(original)).doesNotThrowAnyException();

        IThrowableProxy copy = handedOn().getThrowableProxy();
        assertThat(copy).isNotNull();
        List<IThrowableProxy> copied = chain(copy);
        assertThat(copied)
                .hasSizeLessThanOrEqualTo(RedactedThrowableProxy.MAX_PROXIES)
                .hasSizeGreaterThan(64);
        assertThat(copied)
                .extracting(IThrowableProxy::getMessage)
                .containsOnly(WITHHELD, RedactedThrowableProxy.BEYOND_BOUND)
                .contains(RedactedThrowableProxy.BEYOND_BOUND);
    }

    @Test
    void afterDoAppendTheCopyReachesNothingOfTheOriginal() {
        IllegalStateException top = leaky("top");
        top.initCause(new IllegalArgumentException("cause " + leakValues()));
        top.addSuppressed(new UnsupportedOperationException("suppressed " + leakValues()));
        Object plain = new SafeTextTest.Returning();
        List<Object> list = new ArrayList<>(List.of(leaky("in list")));
        ObjectGraphTest.Secret deep = new ObjectGraphTest.Secret();
        List<Object> innerList = new ArrayList<>(List.of(deep));
        Object[] nested = {innerList};
        // An attached appender keeps the copy (as an asynchronous appender's queue would) and asks for caller data.
        ListAppender<ILoggingEvent> asking = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                event.getCallerData();
                super.append(event);
            }
        };
        asking.setContext(harness.context);
        asking.start();
        harness.redacting.addAppender(asking);

        harness.logger
                .atError()
                .addKeyValue("k", leaky("kvp"))
                .setMessage("one {} two {} three {} four {}")
                .addArgument(plain)
                .addArgument(list)
                .addArgument("text")
                .addArgument(nested)
                .setCause(top)
                .log();

        ILoggingEvent original = harness.lastOriginal();
        Set<Object> forbidden = Collections.newSetFromMap(new IdentityHashMap<>());
        forbidden.add(original);
        forbidden.add(original.getArgumentArray());
        forbidden.addAll(Arrays.asList(original.getArgumentArray()));
        forbidden.add(list.getFirst());
        forbidden.add(innerList);
        forbidden.add(deep); // an argument's object inside a list inside an array
        forbidden.addAll(chain(original.getThrowableProxy()));
        forbidden.add(top);
        forbidden.add(top.getCause());
        forbidden.addAll(Arrays.asList(top.getSuppressed()));
        forbidden.add(original.getKeyValuePairs().getFirst().value);
        ILoggingEvent copy = handedOn();
        assertThat(asking.list).containsExactly(copy);

        Set<Object> reached = ObjectGraph.reachableFrom(copy, forbidden);

        assertThat(reached).hasSizeGreaterThan(10);
        for (Object value : reached) {
            // By identity (the set is an identity set): no equals() of a reached object runs.
            assertThat(forbidden.contains(value))
                    .as("reached %s", value.getClass().getName())
                    .isFalse();
        }
        assertThat(copy.getCallerData()).isNotEmpty().isSameAs(original.getCallerData());
    }

    @Test
    void callerDataNeverAskedForDuringTheHandOnIsEmptyAfterwards() {
        harness.logger.info("caller");

        ILoggingEvent copy = handedOn();
        assertThat(copy.hasCallerData()).isFalse();
        assertThat(copy.getCallerData()).isEmpty();
    }

    // ---- Correction 2, round 2 ----

    @Test
    void aRootWithSixHundredSuppressedThrowablesIsOneBoundedProxy() {
        IllegalStateException top = leaky("top");
        for (int i = 0; i < 600; i++) {
            top.addSuppressed(new IllegalArgumentException("suppressed " + i + " " + leakValues()));
        }

        harness.logger.error("wide", top);

        IThrowableProxy original = harness.lastOriginal().getThrowableProxy();
        IThrowableProxy copy = handedOn().getThrowableProxy();
        assertThat(chain(copy)).hasSize(1);
        assertThat(copy.getMessage()).isEqualTo(RedactedThrowableProxy.BEYOND_BOUND);
        assertThat(copy.getCause()).isNull();
        assertThat(copy.getSuppressed()).isEmpty();
        assertThat(copy.getClassName()).isEqualTo(original.getClassName());
        assertThat(copy.getStackTraceElementProxyArray()).containsExactly(original.getStackTraceElementProxyArray());
    }

    /**
     * A root with a cause and 20 suppressed throwables, each of the 21 with a cause and 30 suppressed throwables of its
     * own. The root reserves 21 places (22 used); each branch that fits reserves 31 more. After n whole branches 22 + 31n
     * places are used; a 16th would need 22 + 31 * 16 = 518 > 512. So the cause and suppressed 0 to 13 (15 branches)
     * are whole, suppressed 14 to 19 (6) are bounded: 1 + 21 + 15 * 31 = 487 proxies.
     */
    @Test
    void aWideThreeLevelGraphIsCopiedInOrderWithinTheProxyBound() {
        IllegalStateException top = new IllegalStateException("top " + leakValues(), branch(0));
        for (int i = 1; i <= 20; i++) {
            top.addSuppressed(branch(i));
        }

        harness.logger.error("wide and deep", top);

        IThrowableProxy original = harness.lastOriginal().getThrowableProxy();
        IThrowableProxy copy = handedOn().getThrowableProxy();
        List<IThrowableProxy> copied = chain(copy);
        assertThat(copied).hasSize(487).hasSizeLessThanOrEqualTo(RedactedThrowableProxy.MAX_PROXIES);
        assertThat(copied)
                .extracting(IThrowableProxy::getMessage)
                .containsOnly(WITHHELD, RedactedThrowableProxy.BEYOND_BOUND);
        assertWhole(copy.getCause(), original.getCause());
        for (int i = 0; i < 20; i++) {
            IThrowableProxy branch = copy.getSuppressed()[i];
            IThrowableProxy originalBranch = original.getSuppressed()[i];
            if (i < 14) {
                assertWhole(branch, originalBranch);
            } else {
                assertThat(branch.getMessage()).as("suppressed %s", i).isEqualTo(RedactedThrowableProxy.BEYOND_BOUND);
                assertThat(branch.getCause()).isNull();
                assertThat(branch.getSuppressed()).isEmpty();
                assertThat(branch.getClassName()).isEqualTo(originalBranch.getClassName());
                assertThat(branch.getStackTraceElementProxyArray())
                        .containsExactly(originalBranch.getStackTraceElementProxyArray());
            }
        }
    }

    private static IllegalStateException branch(int index) {
        IllegalStateException branch = new IllegalStateException(
                "branch " + index + " " + leakValues(), new IllegalArgumentException("branch cause " + leakValues()));
        for (int i = 0; i < 30; i++) {
            branch.addSuppressed(new UnsupportedOperationException("leaf " + i + " " + leakValues()));
        }
        return branch;
    }

    private static void assertWhole(IThrowableProxy branch, IThrowableProxy originalBranch) {
        assertThat(branch.getMessage()).isEqualTo(WITHHELD);
        assertThat(branch.getClassName()).isEqualTo(originalBranch.getClassName());
        assertThat(branch.getCause()).isNotNull();
        assertThat(branch.getCause().getMessage()).isEqualTo(WITHHELD);
        assertThat(branch.getSuppressed()).hasSize(30);
    }

    @Test
    void anAsynchronousAppenderWithCallerDataReadsTheOriginalsCallerDataBeforeAndAfterTheRelease() throws Exception {
        AsyncReads reads = handOnThroughAsync(true);

        StackTraceElement[] originals = reads.original().cachedCallerData();
        assertThat(originals).isNotEmpty();
        assertThat(reads.beforeRelease()).isSameAs(originals);
        assertThat(reads.afterRelease()).isSameAs(originals);
        assertThat(reads.worker()).isNotSameAs(Thread.currentThread());
        assertThat(reads.original().callerDataThreads())
                .doesNotContain(reads.worker())
                .containsOnly(Thread.currentThread());
    }

    @Test
    void anAsynchronousAppenderWithoutCallerDataGetsNoneAndNeverTouchesTheOriginal() throws Exception {
        AsyncReads reads = handOnThroughAsync(false);

        assertThat(reads.beforeRelease()).isEmpty();
        assertThat(reads.afterRelease()).isEmpty();
        assertThat(reads.worker()).isNotSameAs(Thread.currentThread());
        // Only the logging thread asked the original (the release checks whether it had worked caller data out).
        assertThat(reads.original().callerDataThreads())
                .doesNotContain(reads.worker())
                .containsOnly(Thread.currentThread());
    }

    /** What the worker of a real AsyncAppender read from the copy, before and after the release. */
    private record AsyncReads(
            StackTraceElement[] beforeRelease, StackTraceElement[] afterRelease, Thread worker, SpyEvent original) {}

    /**
     * Hands an event on through a real {@link AsyncAppender} (with a probe behind it), and a second attached appender
     * that holds the logging thread until the worker has read the caller data once; the worker reads again after
     * {@code doAppend} (and with it the release) has returned.
     */
    private AsyncReads handOnThroughAsync(boolean includeCallerData) throws InterruptedException {
        CountDownLatch workerAsked = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        CountDownLatch workerDone = new CountDownLatch(1);
        AtomicReference<StackTraceElement[]> before = new AtomicReference<>();
        AtomicReference<StackTraceElement[]> after = new AtomicReference<>();
        AtomicReference<Thread> worker = new AtomicReference<>();
        AppenderBase<ILoggingEvent> probe = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                worker.set(Thread.currentThread());
                before.set(event.getCallerData());
                workerAsked.countDown();
                try {
                    if (released.await(10, TimeUnit.SECONDS)) {
                        after.set(event.getCallerData());
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                workerDone.countDown();
            }
        };
        probe.setContext(harness.context);
        probe.start();
        AsyncAppender async = new AsyncAppender();
        async.setContext(harness.context);
        async.setName("ASYNC");
        async.setIncludeCallerData(includeCallerData);
        async.addAppender(probe);
        async.start();
        AppenderBase<ILoggingEvent> holding = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                try {
                    workerAsked.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        holding.setContext(harness.context);
        holding.start();
        harness.redacting.addAppender(async);
        harness.redacting.addAppender(holding);
        SpyEvent original = new SpyEvent(harness);

        harness.redacting.doAppend(original); // returns after the release
        assertThat(workerAsked.getCount())
                .as("the worker read before the release")
                .isZero();
        released.countDown();

        assertThat(workerDone.await(10, TimeUnit.SECONDS)).isTrue();
        async.stop();
        assertThat(before.get()).isNotNull();
        assertThat(after.get()).isNotNull();
        return new AsyncReads(before.get(), after.get(), worker.get(), original);
    }

    /** An original event that records every thread that asks it for caller data. */
    static final class SpyEvent extends LoggingEvent {
        private final List<Thread> threads = new CopyOnWriteArrayList<>();
        private volatile StackTraceElement[] computed;

        SpyEvent(RedactionHarness harness) {
            // The appender's class as the "logger class": the caller data is the frame that called doAppend.
            super(RedactingAppender.class.getName(), harness.logger, Level.WARN, "async", null, null);
        }

        @Override
        public StackTraceElement[] getCallerData() {
            threads.add(Thread.currentThread());
            StackTraceElement[] callerData = super.getCallerData();
            computed = callerData;
            return callerData;
        }

        @Override
        public boolean hasCallerData() {
            threads.add(Thread.currentThread());
            return super.hasCallerData();
        }

        List<Thread> callerDataThreads() {
            return threads;
        }

        /** The array the original worked out, read without asking it again. */
        StackTraceElement[] cachedCallerData() {
            return computed;
        }
    }

    @Test
    void aMarkerOfACustomClassKeepsWhatItHoldsReachableTheStatedLimit() {
        ObjectGraphTest.Secret argument = new ObjectGraphTest.Secret();
        HoldingMarker marker = new HoldingMarker(argument);

        harness.logger.atWarn().addMarker(marker).addArgument(argument).log("with a marker {}");

        ILoggingEvent copy = handedOn();
        Set<Object> stopAt = Collections.newSetFromMap(new IdentityHashMap<>());
        stopAt.add(harness.lastOriginal());
        stopAt.add(harness.lastOriginal().getArgumentArray());
        Set<Object> reached = ObjectGraph.reachableFrom(copy, stopAt);
        Set<Object> byIdentity = Collections.newSetFromMap(new IdentityHashMap<>());
        byIdentity.addAll(reached);
        assertThat(copy.getMarkerList()).containsExactly(marker);
        // The stated limit: the markers are the original's objects, so what a custom marker holds stays reachable.
        assertThat(byIdentity.contains(argument)).isTrue();
        // Through nothing of our own: the original event and its argument array are not reached.
        assertThat(byIdentity.contains(harness.lastOriginal())).isFalse();
        assertThat(byIdentity.contains(harness.lastOriginal().getArgumentArray()))
                .isFalse();
    }

    /** A marker of a test class that holds an object in a field. */
    static final class HoldingMarker implements Marker {
        private static final long serialVersionUID = 1L;
        private final transient Object held;

        HoldingMarker(Object held) {
            this.held = held;
        }

        @Override
        public String getName() {
            return "HOLDING";
        }

        @Override
        public void add(Marker reference) {}

        @Override
        public boolean remove(Marker reference) {
            return false;
        }

        @Override
        @Deprecated
        public boolean hasChildren() {
            return false;
        }

        @Override
        public boolean hasReferences() {
            return false;
        }

        @Override
        public Iterator<Marker> iterator() {
            return Collections.emptyIterator();
        }

        @Override
        public boolean contains(Marker other) {
            return other == this;
        }

        @Override
        public boolean contains(String name) {
            return "HOLDING".equals(name);
        }

        @Override
        public boolean equals(Object other) {
            return other == this;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this) ^ (held == null ? 0 : 1);
        }
    }

    /** An appender implementing {@link Appender} directly, whose doAppend throws an exception holding the values. */
    static final class BareThrowingAppender implements Appender<ILoggingEvent> {
        private Context context;
        private String name = "BARE";
        private boolean started = true;

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void setName(String name) {
            this.name = name;
        }

        @Override
        public void doAppend(ILoggingEvent event) {
            throw new IllegalStateException("appender " + leakValues());
        }

        @Override
        public void start() {
            started = true;
        }

        @Override
        public void stop() {
            started = false;
        }

        @Override
        public boolean isStarted() {
            return started;
        }

        @Override
        public void setContext(Context context) {
            this.context = context;
        }

        @Override
        public Context getContext() {
            return context;
        }

        @Override
        public void addStatus(Status status) {}

        @Override
        public void addInfo(String message) {}

        @Override
        public void addInfo(String message, Throwable throwable) {}

        @Override
        public void addWarn(String message) {}

        @Override
        public void addWarn(String message, Throwable throwable) {}

        @Override
        public void addError(String message) {}

        @Override
        public void addError(String message, Throwable throwable) {}

        @Override
        public void addFilter(Filter<ILoggingEvent> filter) {}

        @Override
        public void clearAllFilters() {}

        @Override
        public List<Filter<ILoggingEvent>> getCopyOfAttachedFiltersList() {
            return List.of();
        }

        @Override
        public FilterReply getFilterChainDecision(ILoggingEvent event) {
            return FilterReply.NEUTRAL;
        }
    }

    /** A hand-written proxy whose cause and only suppressed throwable are the same node of the next level. */
    static final class SharedNode implements IThrowableProxy {
        private final SharedNode next;

        private SharedNode(SharedNode next) {
            this.next = next;
        }

        static SharedNode graph(int levels) {
            SharedNode node = new SharedNode(null);
            for (int i = 1; i < levels; i++) {
                node = new SharedNode(node);
            }
            return node;
        }

        @Override
        public String getMessage() {
            return "shared " + leakValues();
        }

        @Override
        public String getClassName() {
            return "example.SharedNode";
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return new StackTraceElementProxy[0];
        }

        @Override
        public int getCommonFrames() {
            return 0;
        }

        @Override
        public IThrowableProxy getCause() {
            return next;
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            return next == null ? new IThrowableProxy[0] : new IThrowableProxy[] {next};
        }

        @Override
        public boolean isCyclic() {
            return false;
        }
    }

    /** Calls every no-argument method of ILoggingEvent and of the proxies it hands out, deeply. */
    private static void assertNothingOf(ILoggingEvent event, Object[] originalArguments) {
        Set<Object> arguments = Collections.newSetFromMap(new IdentityHashMap<>());
        arguments.addAll(Arrays.asList(originalArguments));
        List<Object> reached = new ArrayList<>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        explore(event, ILoggingEvent.class, reached, visited);
        for (Object value : reached) {
            assertThat(arguments).as("an argument object is exposed").doesNotContain(value);
            assertThat(value).isNotInstanceOf(Throwable.class);
            String text = String.valueOf(value);
            MarkerAssertions.lacks(text, SyntheticMarkers.LEAK_VALUES);
        }
    }

    private static void explore(Object target, Class<?> type, List<Object> reached, Set<Object> visited) {
        if (!visited.add(target)) {
            return;
        }
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (method.getName().equals("prepareForDeferredProcessing")) {
                continue;
            }
            Object result;
            try {
                result = method.invoke(target);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(method.getName(), e);
            }
            value(result, reached, visited);
        }
    }

    private static void value(Object result, List<Object> reached, Set<Object> visited) {
        if (result == null) {
            return;
        }
        reached.add(result);
        switch (result) {
            case IThrowableProxy proxy -> explore(proxy, IThrowableProxy.class, reached, visited);
            case Object[] array -> {
                for (Object element : array) {
                    value(element, reached, visited);
                }
            }
            case Collection<?> collection -> collection.forEach(element -> value(element, reached, visited));
            case Map<?, ?> map ->
                map.forEach((k, v) -> {
                    value(k, reached, visited);
                    value(v, reached, visited);
                });
            case KeyValuePair pair -> {
                value(pair.key, reached, visited);
                value(pair.value, reached, visited);
            }
            case LoggerContextVO vo -> value(vo.getPropertyMap(), reached, visited);
            case StackTraceElementProxy frame -> value(frame.getStackTraceElement(), reached, visited);
            default -> {}
        }
    }

    /** A proxy that passes everything through to another (so it is not logback's own ThrowableProxy). */
    static class Delegating implements IThrowableProxy {
        private final IThrowableProxy target;

        Delegating(IThrowableProxy target) {
            this.target = target;
        }

        @Override
        public String getMessage() {
            return target.getMessage();
        }

        @Override
        public String getOverridingMessage() {
            return target.getOverridingMessage();
        }

        @Override
        public String getClassName() {
            return target.getClassName();
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return target.getStackTraceElementProxyArray();
        }

        @Override
        public int getCommonFrames() {
            return target.getCommonFrames();
        }

        @Override
        public IThrowableProxy getCause() {
            return target.getCause();
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            return target.getSuppressed();
        }

        @Override
        public boolean isCyclic() {
            return target.isCyclic();
        }
    }

    /** A custom proxy that is its own cause and its own suppressed throwable. */
    static final class SelfCaused implements IThrowableProxy {
        @Override
        public String getMessage() {
            return "self " + leakValues();
        }

        @Override
        public String getClassName() {
            return "example.SelfCaused";
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return new StackTraceElementProxy[0];
        }

        @Override
        public int getCommonFrames() {
            return 0;
        }

        @Override
        public IThrowableProxy getCause() {
            return this;
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            return new IThrowableProxy[] {this};
        }

        @Override
        public boolean isCyclic() {
            return false;
        }
    }

    /** An event that counts calls to the two methods that would format the original's arguments. */
    static final class Counting extends LoggingEvent {
        int formatted;
        int prepared;

        Counting(RedactionHarness harness) {
            super("fqcn", harness.logger, Level.INFO, "counted {}", null, new Object[] {1});
        }

        @Override
        public String getFormattedMessage() {
            formatted++;
            return super.getFormattedMessage();
        }

        @Override
        public void prepareForDeferredProcessing() {
            prepared++;
            super.prepareForDeferredProcessing();
        }
    }
}
