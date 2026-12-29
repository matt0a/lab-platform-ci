package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.IdentifierShaped;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link SafeText} (plan M2.6a): a throwable anywhere in an argument is its class name; containers are walked by our
 * code within bounds; a throwing {@code toString()} gives a fixed text and nothing reaches standard output or error.
 * All values are synthetic.
 */
@MarkerBoundary
class SafeTextTest {

    static final String PATIENT_CODE = "P-7F3K9Q";
    static final String ACCESSION = "NPHRL-260101-0042";
    // The free text and the values with it are the registry's SyntheticMarkers.LEAK_NOTE and
    // SyntheticMarkers.LEAK_VALUES (Amendment 14, correction 2), as in the redaction harness.

    /** The patient code, the accession number and the free text, as the tests' objects print them. */
    static String leakValues() {
        return SyntheticMarkers.LEAK_VALUES.boundaryText();
    }

    private static final String ISE = IllegalStateException.class.getName();
    private static final String CLASS_PREFIX = SafeTextTest.class.getPackageName() + ".";

    private static IllegalStateException leaky() {
        return new IllegalStateException("record " + leakValues());
    }

    private static void assertNoValues(String text) {
        MarkerAssertions.lacks(text, SyntheticMarkers.LEAK_VALUES);
    }

    @Test
    void aThrowableAtTheTopIsItsClassName() {
        String text = SafeText.of(leaky());

        assertThat(text).isEqualTo(ISE);
        assertNoValues(text);
    }

    @Test
    void aThrowableInsideAnObjectArrayIsItsClassName() {
        String text = SafeText.of(new Object[] {"a", leaky()});

        assertThat(text).isEqualTo("[a, " + ISE + "]");
        assertNoValues(text);
    }

    @Test
    void aThrowableThreeArraysDeepIsItsClassName() {
        String text = SafeText.of(new Object[] {new Object[] {new Object[] {leaky()}}});

        assertThat(text).isEqualTo("[[[" + ISE + "]]]");
        assertNoValues(text);
    }

    @Test
    void aThrowableInAListInAMapValueIsItsClassName() {
        String text = SafeText.of(Map.of("k", List.of(leaky())));

        assertThat(text).isEqualTo("{k=[" + ISE + "]}");
        assertNoValues(text);
    }

    @Test
    void aThrowableAsAMapKeyIsItsClassName() {
        String text = SafeText.of(Map.of(leaky(), "v"));

        assertThat(text).isEqualTo("{" + ISE + "=v}");
        assertNoValues(text);
    }

    @Test
    void aSubclassOfAListedContainerIsItsIdentityAndNeverWalked() {
        // Correction 2: before it, these were walked ("[a, 1]", "{k=v}"); an anonymous subclass is not a listed class.
        List<Object> talkative = new ArrayList<>(List.of("a", 1)) {
            @Override
            public Iterator<Object> iterator() {
                CALLS.incrementAndGet();
                return super.iterator();
            }

            @Override
            public String toString() {
                CALLS.incrementAndGet();
                return "list " + leakValues();
            }
        };
        Map<Object, Object> talkativeMap = new LinkedHashMap<>(Map.of("k", "v")) {
            @Override
            public Set<Map.Entry<Object, Object>> entrySet() {
                CALLS.incrementAndGet();
                return super.entrySet();
            }

            @Override
            public String toString() {
                CALLS.incrementAndGet();
                return "map " + leakValues();
            }
        };
        CALLS.set(0);

        assertThat(SafeText.of(talkative)).isEqualTo(identity(simpleOrBinary(talkative.getClass()), talkative));
        assertThat(SafeText.of(talkativeMap))
                .isEqualTo(identity(simpleOrBinary(talkativeMap.getClass()), talkativeMap));
        assertThat(CALLS).hasValue(0);
    }

    @Test
    void anObjectArrayThatHoldsItselfEnds() {
        Object[] array = new Object[2];
        array[0] = "a";
        array[1] = array;

        assertThat(SafeText.of(array)).isEqualTo("[a, " + SafeText.WITHHELD + "]");
    }

    @Test
    void aListThatHoldsItselfEnds() {
        List<Object> list = new ArrayList<>();
        list.add("a");
        list.add(list);

        assertThat(SafeText.of(list)).isEqualTo("[a, " + SafeText.WITHHELD + "]");
    }

    @Test
    void aMapThatHoldsItselfEnds() {
        Map<Object, Object> map = new LinkedHashMap<>();
        map.put("self", map);

        assertThat(SafeText.of(map)).isEqualTo("{self=" + SafeText.WITHHELD + "}");
    }

    @Test
    void theSameContainerTwiceSideBySideIsNotACycle() {
        List<String> shared = List.of("x");

        assertThat(SafeText.of(List.of(shared, shared))).isEqualTo("[[x], [x]]");
    }

    @Test
    void aContainerOfFiftyOneElementsIsCutAtFifty() {
        List<Integer> list = IntStream.range(0, 51).boxed().collect(Collectors.toCollection(ArrayList::new));
        String text = SafeText.of(list);

        assertThat(text).endsWith(", 48, 49, " + SafeText.WITHHELD + "]").doesNotContain("50");
        assertThat(SafeText.of(IntStream.range(0, 50).boxed().collect(Collectors.toCollection(ArrayList::new))))
                .endsWith(", 49]")
                .doesNotContain(SafeText.WITHHELD);
        assertThat(SafeText.of(IntStream.range(0, 51).toArray()))
                .endsWith(", 49, " + SafeText.WITHHELD + "]")
                .doesNotContain("50");
        Map<Integer, Integer> map = new LinkedHashMap<>();
        IntStream.range(0, 51).forEach(i -> map.put(i, i));
        assertThat(SafeText.of(map)).endsWith(", 49=49, " + SafeText.WITHHELD + "}");
    }

    @Test
    void aContainerFiveLevelsDeepIsCutAtTheFourth() {
        Object five = List.of(List.of(List.of(List.of(List.of(leaky())))));
        Object four = List.of(List.of(List.of(List.of("x"))));

        assertThat(SafeText.of(five)).isEqualTo("[[[[" + SafeText.WITHHELD + "]]]]");
        assertThat(SafeText.of(four)).isEqualTo("[[[[x]]]]");
        assertThat(SafeText.of(new Object[] {new Object[] {new Object[] {new Object[] {new int[] {1}}}}}))
                .isEqualTo("[[[[" + SafeText.WITHHELD + "]]]]");
    }

    /**
     * Code review of M2-U2a, round 1, finding 1: an argument longer than the budget is withheld WHOLE, nothing of it
     * printed; one of exactly the budget is printed as it is. A container whose rendering passes the budget is withheld
     * whole too.
     */
    @Test
    void anArgumentLongerThanTheBudgetIsWithheldWhole() {
        assertThat(SafeText.of("a".repeat(3_000))).isEqualTo(SafeText.TOO_LONG);
        assertThat(SafeText.of("a".repeat(SafeText.MAX_CHARS + 1))).isEqualTo(SafeText.TOO_LONG);
        assertThat(SafeText.of("c".repeat(SafeText.MAX_CHARS))).isEqualTo("c".repeat(SafeText.MAX_CHARS));
        String many = SafeText.of(
                IntStream.range(0, 40).mapToObj(i -> "b".repeat(100)).collect(Collectors.toCollection(ArrayList::new)));
        assertThat(many).isEqualTo(SafeText.TOO_LONG);
        // Nine elements of 200 characters and their separators: 1,818 characters, within the budget.
        List<String> fits = IntStream.range(0, 9).mapToObj(i -> "d".repeat(200)).toList();
        assertThat(SafeText.of(fits)).isEqualTo(fits.toString());
    }

    // ---- No cut at all (privacy review of M2-U2a, finding 1; code review round 1, finding 1) ----

    /** The registry's identifier-shaped values. */
    static final List<Marker> SHAPES =
            List.of(IdentifierShaped.PATIENT, IdentifierShaped.ACCESSION, IdentifierShaped.ACCESSION_2);

    /**
     * Where the value stands in the one argument: alone after filler, after plain words, as a list's element, as a
     * map's key, as a map's value. {@code opening} is what the walk writes before the argument's text.
     */
    enum Placement {
        ARGUMENT(""),
        AFTER_WORDS(""),
        ELEMENT("["),
        MAP_KEY("{"),
        MAP_VALUE("{k=");

        final String opening;

        Placement(String opening) {
            this.opening = opening;
        }
    }

    /** The text before the value: {@code n} characters, letters and spaces only (no hyphen, so no shape). */
    static String before(Placement placement, int n) {
        return placement == Placement.AFTER_WORDS
                ? "note on the run ".repeat(n / 16 + 1).substring(0, n)
                : "a".repeat(n);
    }

    /**
     * The argument whose walk would reach the {@value SafeText#MAX_CHARS}-character budget {@code k} characters into
     * the value (where a cut would once have fallen).
     */
    static Object acrossTheCut(Placement placement, Marker shape, int k) {
        int filler = SafeText.MAX_CHARS - placement.opening.length() - k;
        Marker text = SyntheticMarkers.compose(before(placement, filler), shape, " tail");
        // Each text a whole argument or a whole return value: the shapes the marker guard allows (L3, round 2).
        if (placement == Placement.ELEMENT) {
            return List.of(text.boundaryText());
        }
        if (placement == Placement.MAP_KEY) {
            return Map.of(text.boundaryText(), "v");
        }
        if (placement == Placement.MAP_VALUE) {
            return Map.of("k", text.boundaryText());
        }
        return text.boundaryText();
    }

    /** The number of characters of an identifier-shaped value (for a test class that does not read marker texts). */
    static int lengthOf(Marker shape) {
        return shape.boundaryText().length();
    }

    /** What the walk must give for such an argument: nothing of it, the fixed token alone. */
    static String expectedAcrossTheCut(Placement placement, Marker shape, int k) {
        return SafeText.TOO_LONG;
    }

    /** The first {@code k} characters of an identifier-shaped value (a test builds a value across two places). */
    static String head(Marker shape, int k) {
        return shape.boundaryText().substring(0, k);
    }

    /** The value's characters from {@code k} on. */
    static String tail(Marker shape, int k) {
        return shape.boundaryText().substring(k);
    }

    /**
     * Each identifier-shaped value of the registry, standing where the budget would fall at every offset 1 to n-1, in
     * every placement (a string argument, after words, a list's element, a map's key and value): the argument is
     * withheld whole, so the text is the token alone and holds no run of four characters of the value. With the old cut
     * restored, the text would end with the value's first characters (the planted fault).
     */
    @Test
    void aValueAcrossTheBudgetLeavesNothingOfTheArgumentAtEveryOffset() {
        List<String> wrong = new ArrayList<>();
        int cases = 0;
        for (Marker shape : SHAPES) {
            for (Placement placement : Placement.values()) {
                for (int k = 1; k < shape.boundaryText().length(); k++) {
                    cases++;
                    String where = placement + ", " + shape.name() + ", offset " + k;
                    String text = SafeText.of(acrossTheCut(placement, shape, k));
                    try {
                        MarkerAssertions.lacksFragments(text, shape, 4);
                    } catch (AssertionError fragments) {
                        wrong.add(where + ": " + fragments.getMessage());
                        continue;
                    }
                    if (!text.equals(expectedAcrossTheCut(placement, shape, k))) {
                        wrong.add(where + ": not withheld whole");
                    }
                }
            }
        }
        assertThat(cases).as("cases").isEqualTo(Placement.values().length * (7 + 16 + 16));
        assertThat(wrong)
                .as("placements and offsets where something of the argument is printed")
                .isEmpty();
    }

    /** A surrogate pair where the budget falls: no pair is ever split, because the argument is withheld whole. */
    @Test
    void aSurrogatePairAtTheBudgetIsWithheldWithItsArgument() {
        String pair = new String(Character.toChars(0x1F600));

        assertThat(SafeText.of("a".repeat(SafeText.MAX_CHARS - 1) + pair + "b")).isEqualTo(SafeText.TOO_LONG);
        assertThat(SafeText.of("a".repeat(SafeText.MAX_CHARS - 2) + pair))
                .isEqualTo("a".repeat(SafeText.MAX_CHARS - 2) + pair);
    }

    /**
     * Note 6 of the privacy review of M2-U2a: a {@code URI} is no longer printed through its {@code toString()} (its
     * text can carry user-info and a query); it prints like any unlisted object, as its class and identity.
     */
    @Test
    void aUriIsItsClassAndIdentity() {
        URI uri = URI.create("http://reader:note@example.invalid/path?query=note");

        assertThat(SafeText.of(uri)).isEqualTo("URI@" + Integer.toHexString(System.identityHashCode(uri)));
    }

    @Test
    void primitiveArraysAreWalked() {
        assertThat(SafeText.of(new int[] {1, 2})).isEqualTo("[1, 2]");
        assertThat(SafeText.of(new long[] {3L})).isEqualTo("[3]");
        assertThat(SafeText.of(new char[] {'a', 'b'})).isEqualTo("char[2]"); // correction 2: was "[a, b]"
        assertThat(SafeText.of(new boolean[] {true, false})).isEqualTo("[true, false]");
        assertThat(SafeText.of(new double[] {1.5})).isEqualTo("[1.5]");
        assertThat(SafeText.of(new byte[] {7})).isEqualTo("byte[1]"); // correction 2: was "[7]"
        assertThat(SafeText.of(new int[0])).isEqualTo("[]");
    }

    @Test
    void plainValuesUseTheirOwnToString() {
        UUID id = UUID.fromString("0190a8b2-7c3d-7e4f-8a1b-2c3d4e5f6a7b");

        assertThat(SafeText.of(null)).isEqualTo("null");
        assertThat(SafeText.of("text")).isEqualTo("text");
        assertThat(SafeText.of(42)).isEqualTo("42");
        assertThat(SafeText.of(true)).isEqualTo("true");
        assertThat(SafeText.of('x')).isEqualTo("x");
        assertThat(SafeText.of(id)).isEqualTo(id.toString());
        assertThat(SafeText.of(LocalDate.of(2026, 12, 10))).isEqualTo("2026-12-10");
        assertThat(SafeText.of(Instant.parse("2026-12-10T12:00:00Z"))).isEqualTo("2026-12-10T12:00:00Z");
        assertThat(SafeText.of(Duration.ofMinutes(5))).isEqualTo("PT5M");
        assertThat(SafeText.of(new Object[] {null})).isEqualTo("[null]");
    }

    /** Counts every call of a test double's own code. */
    static final AtomicInteger CALLS = new AtomicInteger();

    @BeforeEach
    void resetCalls() {
        CALLS.set(0);
    }

    /** {@code SimpleName@hex} of the object's identity, which is what an unlisted object prints as. */
    private static String identity(String simpleName, Object value) {
        return simpleName + "@" + Integer.toHexString(System.identityHashCode(value));
    }

    @Test
    void anUnlistedTypeIsItsClassAndIdentityAndItsToStringNeverRuns() {
        Returning returning = new Returning();
        Throwing throwing = new Throwing();

        Captured captured = Captured.during(() -> {
            assertThat(SafeText.of(returning)).isEqualTo(identity("Returning", returning));
            assertThat(SafeText.of(throwing)).isEqualTo(identity("Throwing", throwing));
            assertThat(SafeText.of(List.of("a", throwing))).isEqualTo("[a, " + identity("Throwing", throwing) + "]");
        });

        assertThat(CALLS).hasValue(0);
        assertNoValues(captured.out());
        assertNoValues(captured.err());
        assertThat(captured.out() + captured.err()).doesNotContain("SLF4J(E)").doesNotContain("SLF4J");
    }

    @Test
    void anAnonymousClassIsItsBinaryNameAndIdentity() {
        Object anonymous = new Object() {
            @Override
            public String toString() {
                CALLS.incrementAndGet();
                return leakValues();
            }
        };

        assertThat(SafeText.of(anonymous))
                .isEqualTo(identity(anonymous.getClass().getName().substring(CLASS_PREFIX.length()), anonymous))
                .startsWith("SafeTextTest$");
        assertThat(CALLS).hasValue(0);
    }

    @Test
    void anOptionalAnAtomicReferenceAndARecordHoldingAThrowableAreTheirIdentity() {
        Optional<IllegalStateException> optional = Optional.of(leaky());
        AtomicReference<IllegalStateException> reference = new AtomicReference<>(leaky());
        Holder holder = new Holder(leaky());

        assertThat(SafeText.of(optional)).isEqualTo(identity("Optional", optional));
        assertThat(SafeText.of(reference)).isEqualTo(identity("AtomicReference", reference));
        assertThat(SafeText.of(holder)).isEqualTo(identity("Holder", holder));
        assertNoValues(SafeText.of(new Object[] {optional, reference, holder}));
        // Not vacuous: their own toString() would print the message.
        assertThat(optional.toString()).contains(PATIENT_CODE);
        assertThat(reference.toString()).contains(PATIENT_CODE);
        assertThat(holder.toString()).contains(PATIENT_CODE);
    }

    @Test
    void anEnumIsItsNameAndAnOverriddenToStringNeverRuns() {
        Captured captured = Captured.during(() -> {
            assertThat(SafeText.of(ReturningEnum.ONE)).isEqualTo("ONE");
            assertThat(SafeText.of(ThrowingEnum.TWO)).isEqualTo("TWO");
            assertThat(SafeText.of(BodiedEnum.PLAIN)).isEqualTo("PLAIN");
            assertThat(SafeText.of(BodiedEnum.WITH_BODY)).isEqualTo("WITH_BODY");
            assertThat(SafeText.of(TimeUnit.SECONDS)).isEqualTo("SECONDS");
        });

        assertThat(CALLS).hasValue(0);
        assertThat(BodiedEnum.WITH_BODY.getClass()).isNotEqualTo(BodiedEnum.class); // the constant has its own body
        assertNoValues(captured.out() + captured.err());
    }

    @Test
    void aClassAndACharsetUseTheirFinalAccessors() {
        assertThat(SafeText.of(String.class)).isEqualTo("java.lang.String");
        assertThat(SafeText.of(StandardCharsets.UTF_8)).isEqualTo("UTF-8");
    }

    /**
     * Amendment 13, correction 4, the fourth kind: a {@code Method} is its declaring class's name, a dot and its name,
     * never its {@code toString()} (which adds modifiers, the return type and the parameter types). This is how Spring
     * Modulith's failed-listener line names the listener. Inside a walked container too; and {@code Method} is not one
     * of the listed classes (it is a kind, not a value printed through its own {@code toString()}).
     */
    @Test
    void aMethodIsItsDeclaringClassAndName() throws Exception {
        java.lang.reflect.Method own = SafeTextTest.class.getDeclaredMethod("aMethodIsItsDeclaringClassAndName");
        java.lang.reflect.Method overloaded = String.class.getMethod("valueOf", int.class);
        java.lang.reflect.Method nested = Captured.class.getDeclaredMethod("out");

        assertThat(SafeText.of(own)).isEqualTo(SafeTextTest.class.getName() + ".aMethodIsItsDeclaringClassAndName");
        assertThat(SafeText.of(overloaded))
                .isEqualTo("java.lang.String.valueOf")
                .isNotEqualTo(overloaded.toString());
        assertThat(SafeText.of(nested)).isEqualTo(Captured.class.getName() + ".out");
        assertThat(SafeText.of(new ArrayList<>(List.of(own, "text"))))
                .isEqualTo("[" + SafeTextTest.class.getName() + ".aMethodIsItsDeclaringClassAndName, text]");
        assertThat(SafeText.LISTED).doesNotContain(java.lang.reflect.Method.class);
    }

    @Test
    void subclassesOfListedTypesAreTheirIdentityAndTheirCodeNeverRuns() throws Exception {
        List<Object> values = List.of(
                new ReturningDecimal(),
                new ThrowingDecimal(),
                new ReturningFile(),
                new ThrowingFile(),
                new ReturningSocketAddress(),
                new ThrowingSocketAddress(),
                countingPath(false),
                countingPath(true));
        CALLS.set(0);

        Captured captured = Captured.during(() -> {
            for (Object value : values) {
                String text = SafeText.of(value);
                assertThat(text)
                        .isEqualTo(identity(simpleOrBinary(value.getClass()), value))
                        .doesNotContain(PATIENT_CODE);
            }
        });

        assertThat(CALLS).hasValue(0);
        assertNoValues(captured.out() + captured.err());
        // Not vacuous: the exact listed classes are printed through their toString().
        assertThat(SafeText.of(new BigDecimal("1.50"))).isEqualTo("1.50");
        assertThat(SafeText.of(new File("data"))).isEqualTo("data");
        assertThat(SafeText.of(InetSocketAddress.createUnresolved("db.invalid", 5432)))
                .isEqualTo(
                        InetSocketAddress.createUnresolved("db.invalid", 5432).toString());
    }

    @Test
    void aUrlWithItsOwnHandlerIsItsIdentityAndTheHandlerIsNeverCalled() throws Exception {
        URL url = URL.of(URI.create("http://example.invalid/x"), new CountingHandler());
        CALLS.set(0);

        String text = SafeText.of(url);

        assertThat(text).isEqualTo(identity("URL", url));
        assertThat(CALLS).hasValue(0);
        // Not vacuous: the URL's own toString() goes through the handler.
        assertThat(url.toString()).contains(PATIENT_CODE);
        assertThat(CALLS).hasPositiveValue();
    }

    @Test
    void aCharBufferWrappingAForeignSequenceIsItsIdentityAndTheSequenceIsNeverCalled() {
        CharSequence foreign = countingSequence();
        CharBuffer buffer = CharBuffer.wrap(foreign);
        CALLS.set(0);

        String text = SafeText.of(buffer);

        assertThat(text)
                .startsWith(simpleOrBinary(buffer.getClass()) + "@")
                .isEqualTo(identity(simpleOrBinary(buffer.getClass()), buffer));
        assertThat(CALLS).hasValue(0);
        assertNoValues(text);
        // Not vacuous: the buffer's own toString() reads the foreign sequence.
        assertThat(buffer.toString()).contains(PATIENT_CODE);
        assertThat(CALLS).hasPositiveValue();
    }

    @Test
    void theListedSetIsExactlyTheClassesTheStepNames() {
        assertThat(SafeText.LISTED)
                .containsExactlyInAnyOrder(
                        String.class,
                        StringBuilder.class,
                        StringBuffer.class,
                        Byte.class,
                        Short.class,
                        Integer.class,
                        Long.class,
                        Float.class,
                        Double.class,
                        BigInteger.class,
                        BigDecimal.class,
                        AtomicInteger.class,
                        AtomicLong.class,
                        Boolean.class,
                        Character.class,
                        UUID.class,
                        LocalDate.class,
                        LocalTime.class,
                        LocalDateTime.class,
                        Instant.class,
                        OffsetDateTime.class,
                        OffsetTime.class,
                        ZonedDateTime.class,
                        Duration.class,
                        Period.class,
                        Year.class,
                        YearMonth.class,
                        MonthDay.class,
                        ZoneOffset.class,
                        Inet4Address.class,
                        Inet6Address.class,
                        InetSocketAddress.class,
                        File.class,
                        Locale.class,
                        StackTraceElement.class);
        assertThat(SafeText.LISTED)
                .doesNotContain(
                        URI.class, URL.class, CharBuffer.class, Path.class, TimeZone.class, ZoneId.class, Object.class);
    }

    @Test
    void everyListedTypePrintsThroughItsOwnToString() throws Exception {
        List<Object> samples = List.of(
                "s",
                new StringBuilder("sb"),
                new StringBuffer("sf"),
                (byte) 1,
                (short) 2,
                3,
                4L,
                5.5f,
                6.5d,
                BigInteger.TEN,
                new BigDecimal("7.25"),
                new AtomicInteger(8),
                new AtomicLong(9),
                true,
                'c',
                UUID.fromString("0190a8b2-7c3d-7e4f-8a1b-2c3d4e5f6a7b"),
                LocalDate.of(2026, 12, 10),
                LocalTime.of(10, 30),
                LocalDateTime.of(2026, 12, 10, 10, 30),
                Instant.parse("2026-12-10T12:00:00Z"),
                OffsetDateTime.of(2026, 12, 10, 10, 30, 0, 0, ZoneOffset.ofHours(-4)),
                OffsetTime.of(10, 30, 0, 0, ZoneOffset.ofHours(-4)),
                ZonedDateTime.of(2026, 12, 10, 10, 30, 0, 0, ZoneOffset.UTC),
                Duration.ofMinutes(5),
                Period.ofDays(3),
                Year.of(2026),
                YearMonth.of(2026, 12),
                MonthDay.of(12, 10),
                ZoneOffset.ofHours(-4),
                InetAddress.getByAddress(new byte[] {127, 0, 0, 1}),
                InetAddress.getByAddress(new byte[16]),
                InetSocketAddress.createUnresolved("db.invalid", 5432),
                new File("data"),
                Locale.UK,
                new StackTraceElement("example.Type", "method", "Type.java", 12));

        assertThat(samples).extracting(Object::getClass).containsExactlyInAnyOrderElementsOf(SafeText.LISTED);
        for (Object sample : samples) {
            assertThat(SafeText.of(sample)).as(sample.getClass().getName()).isEqualTo(sample.toString());
        }
    }

    @Test
    void aContainerWhoseIteratorWouldThrowIsItsIdentityAndNeverCalled() {
        // Correction 2: before it, this list was walked and its throwing iterator gave RENDERING_FAILED; a hand-written
        // list is not a listed container, so its iterator is never called.
        List<Object> broken = new AbstractList<>() {
            @Override
            public Object get(int index) {
                CALLS.incrementAndGet();
                return "x";
            }

            @Override
            public int size() {
                CALLS.incrementAndGet();
                return 1;
            }

            @Override
            public Iterator<Object> iterator() {
                CALLS.incrementAndGet();
                throw new IllegalStateException("iterator " + leakValues());
            }
        };

        Captured captured = Captured.during(() -> assertThat(SafeText.of(List.of("a", broken)))
                .isEqualTo("[a, " + identity(simpleOrBinary(broken.getClass()), broken) + "]"));

        assertThat(CALLS).hasValue(0);
        assertNoValues(captured.out() + captured.err());
    }

    // ---- Correction 2: containers by an exact set; characters and bytes ----

    @Test
    void handWrittenContainersAndJdkWrappersAreTheirIdentityAndNeverCalled() {
        CountingList list = new CountingList();
        CountingMap map = new CountingMap();
        List<Object> containers = List.of(
                list,
                map,
                Collections.unmodifiableList(list),
                Collections.synchronizedList(list),
                Collections.checkedList(list, Object.class),
                Collections.unmodifiableMap(map),
                new ArrayList<Object>(List.of("a", "b", leaky())).subList(0, 3));
        CALLS.set(0);

        Captured captured = Captured.during(() -> {
            for (Object container : containers) {
                assertThat(SafeText.of(container))
                        .as(container.getClass().getName())
                        .isEqualTo(identity(simpleOrBinary(container.getClass()), container));
            }
        });

        assertThat(CALLS).hasValue(0);
        assertNoValues(captured.out() + captured.err());
        // Not vacuous: the wrappers do hand iteration and toString() to the counted list.
        assertThat(Collections.unmodifiableList(list).toString()).contains(PATIENT_CODE);
        assertThat(CALLS).hasPositiveValue();
    }

    @Test
    void theWalkedContainerSetIsExactlyTheClassesTheStepNames() {
        assertThat(SafeText.WALKED_CONTAINERS)
                .containsExactlyInAnyOrderElementsOf(Set.copyOf(List.of(
                        ArrayList.class,
                        LinkedList.class,
                        ArrayDeque.class,
                        HashSet.class,
                        LinkedHashSet.class,
                        HashMap.class,
                        LinkedHashMap.class,
                        TreeMap.class,
                        EnumMap.class,
                        ConcurrentHashMap.class,
                        CopyOnWriteArrayList.class,
                        List.of().getClass(),
                        List.of("a").getClass(),
                        List.of("a", "b", "c").getClass(),
                        Set.of().getClass(),
                        Set.of("a").getClass(),
                        Set.of("a", "b", "c").getClass(),
                        Map.of().getClass(),
                        Map.of("a", "b").getClass(),
                        Map.of("a", "b", "c", "d", "e", "f").getClass(),
                        Arrays.asList("a").getClass(),
                        Collections.emptyList().getClass(),
                        Collections.emptySet().getClass(),
                        Collections.emptyMap().getClass(),
                        Collections.singletonList("a").getClass(),
                        Collections.singleton("a").getClass(),
                        Collections.singletonMap("a", "b").getClass())));
        assertThat(SafeText.WALKED_CONTAINERS)
                .doesNotContain(
                        TreeSet.class,
                        Collections.unmodifiableList(new ArrayList<>()).getClass(),
                        Collections.synchronizedList(new ArrayList<>()).getClass(),
                        new ArrayList<>(List.of("a")).subList(0, 1).getClass());
    }

    @Test
    void everyWalkedContainerIsWalkedAndAThrowableInsideIsItsClassName() {
        IllegalStateException t = leaky();
        EnumMap<TimeUnit, Object> enumMap = new EnumMap<>(TimeUnit.class);
        enumMap.put(TimeUnit.SECONDS, t);
        List<Object> holding = List.of(
                new ArrayList<>(List.of(t)),
                new LinkedList<>(List.of(t)),
                new ArrayDeque<>(List.of(t)),
                new HashSet<>(List.of(t)),
                new LinkedHashSet<>(List.of(t)),
                new HashMap<>(Map.of("k", t)),
                new LinkedHashMap<>(Map.of("k", t)),
                new TreeMap<>(Map.of("k", t)),
                enumMap,
                new ConcurrentHashMap<>(Map.of("k", t)),
                new CopyOnWriteArrayList<>(List.of(t)),
                List.of(t),
                List.of("a", "b", t),
                Set.of(t),
                Set.of("a", "b", t),
                Map.of("k", t),
                Map.of("a", "1", "b", "2", "k", t),
                Arrays.asList(t),
                Collections.singletonList(t),
                Collections.singleton(t),
                Collections.singletonMap("k", t));
        List<Object> empty = List.of(
                List.of(), Set.of(), Map.of(), Collections.emptyList(), Collections.emptySet(), Collections.emptyMap());

        Set<Class<?>> covered = new HashSet<>();
        for (Object container : holding) {
            covered.add(container.getClass());
            assertThat(SafeText.of(container))
                    .as(container.getClass().getName())
                    .contains(ISE)
                    .doesNotContain("@");
            assertNoValues(SafeText.of(container));
        }
        for (Object container : empty) {
            covered.add(container.getClass());
            assertThat(SafeText.of(container))
                    .as(container.getClass().getName())
                    .isIn("[]", "{}");
        }
        assertThat(covered).isEqualTo(SafeText.WALKED_CONTAINERS);
    }

    @Test
    void aWalkedContainerNeverCallsItsElementsHashCodeOrEquals() {
        Returning element = new Returning();
        HashMap<Object, Object> hashMap = new HashMap<>();
        hashMap.put(element, element);
        ConcurrentHashMap<Object, Object> concurrent = new ConcurrentHashMap<>();
        concurrent.put(element, element);
        List<Object> containers = List.of(
                new HashSet<>(List.of(element)),
                new LinkedHashSet<>(List.of(element)),
                hashMap,
                new LinkedHashMap<>(hashMap),
                concurrent,
                Set.of(element),
                Set.of("a", "b", element),
                Map.of(element, "v"),
                Map.of("a", "1", "b", "2", element, "v"));
        CALLS.set(0);

        for (Object container : containers) {
            assertThat(SafeText.of(container))
                    .as(container.getClass().getName())
                    .contains("Returning@");
        }

        assertThat(CALLS).hasValue(0);
    }

    @Test
    void aTreeSetAndItsRangeViewsAreTheirIdentityAndNeverCallTheComparatorOrCompareTo() {
        Comparator<Object> counting = (a, b) -> {
            CALLS.incrementAndGet();
            return Integer.compare(System.identityHashCode(a), System.identityHashCode(b));
        };
        TreeSet<Object> byComparator = new TreeSet<>(counting);
        TreeSet<Ranked> byCompareTo = new TreeSet<>();
        for (int i = 0; i < 5; i++) {
            byComparator.add(new Object[] {i});
            byCompareTo.add(new Ranked(i));
        }
        Object low = byComparator.first();
        Object high = byComparator.last();
        List<Object> sets = List.of(
                byComparator,
                byComparator.subSet(low, true, high, true),
                byComparator.headSet(high),
                byComparator.tailSet(low),
                byCompareTo,
                byCompareTo.subSet(new Ranked(1), new Ranked(4)),
                byCompareTo.headSet(new Ranked(3)),
                byCompareTo.tailSet(new Ranked(2)));
        CALLS.set(0);

        for (Object set : sets) {
            assertThat(set.getClass()).isEqualTo(TreeSet.class); // the trap: a range view is exactly a TreeSet
            assertThat(SafeText.of(set)).isEqualTo(identity("TreeSet", set));
        }

        assertThat(CALLS).hasValue(0);
        // Not vacuous: iterating a range view calls the comparator and compareTo().
        ((TreeSet<?>) sets.get(1)).forEach(element -> {});
        ((TreeSet<?>) sets.get(5)).forEach(element -> {});
        assertThat(CALLS).hasPositiveValue();
    }

    /** An element whose compareTo() counts its calls. */
    record Ranked(int rank) implements Comparable<Ranked> {
        @Override
        public int compareTo(Ranked other) {
            CALLS.incrementAndGet();
            return Integer.compare(rank, other.rank);
        }
    }

    @Test
    void charAndByteArraysAreTheirLengthOnly() {
        assertThat(SafeText.of(PATIENT_CODE.toCharArray())).isEqualTo("char[8]");
        assertThat(SafeText.of(PATIENT_CODE.getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("byte[8]");
        assertThat(SafeText.of(new Object[] {PATIENT_CODE.toCharArray()})).isEqualTo("[char[8]]");
        assertThat(SafeText.of(List.of(PATIENT_CODE.getBytes(StandardCharsets.US_ASCII))))
                .isEqualTo("[byte[8]]");
    }

    @Test
    void aCharacterAsAnElementIsWithheldAndAsTheArgumentIsPrinted() {
        List<Character> characters = new ArrayList<>();
        for (char c : PATIENT_CODE.toCharArray()) {
            characters.add(c);
        }
        Character[] array = characters.toArray(new Character[0]);
        String eightWithheld = "[" + String.join(", ", Collections.nCopies(8, SafeText.WITHHELD)) + "]";

        assertThat(SafeText.of(characters)).isEqualTo(eightWithheld);
        assertThat(SafeText.of(array)).isEqualTo(eightWithheld);
        assertThat(SafeText.of(Map.of('P', 'Q'))).isEqualTo("{" + SafeText.WITHHELD + "=" + SafeText.WITHHELD + "}");
        assertThat(SafeText.of('P')).isEqualTo("P");
    }

    /** A hand-written list whose methods count their calls and would print the values. */
    static final class CountingList extends AbstractList<Object> {
        @Override
        public Object get(int index) {
            CALLS.incrementAndGet();
            return leakValues();
        }

        @Override
        public int size() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public Iterator<Object> iterator() {
            CALLS.incrementAndGet();
            return super.iterator();
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return "list " + leakValues();
        }

        @Override
        public int hashCode() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            CALLS.incrementAndGet();
            return false;
        }
    }

    /** A hand-written map whose methods count their calls and would print the values. */
    static final class CountingMap extends AbstractMap<Object, Object> {
        @Override
        public Set<Map.Entry<Object, Object>> entrySet() {
            CALLS.incrementAndGet();
            return Set.of(Map.entry("k", leakValues()));
        }

        @Override
        public int size() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return "map " + leakValues();
        }

        @Override
        public int hashCode() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            CALLS.incrementAndGet();
            return false;
        }
    }

    /** The name SafeText gives a class: its simple name, or for an anonymous class its binary name without package. */
    private static String simpleOrBinary(Class<?> type) {
        String simple = type.getSimpleName();
        return simple.isEmpty() ? type.getName().substring(type.getName().lastIndexOf('.') + 1) : simple;
    }

    /** An unlisted type whose toString() would return the values; every call of its code is counted. */
    static final class Returning {
        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return leakValues();
        }

        @Override
        public int hashCode() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            CALLS.incrementAndGet();
            return false;
        }
    }

    /** An unlisted type whose toString() would throw an exception holding the values. */
    static final class Throwing {
        @Override
        public String toString() {
            CALLS.incrementAndGet();
            throw new IllegalStateException("toString " + leakValues());
        }
    }

    record Holder(Throwable failure) {}

    enum ReturningEnum {
        ONE;

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return leakValues();
        }
    }

    enum ThrowingEnum {
        TWO;

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            throw new IllegalStateException("enum " + leakValues());
        }
    }

    enum BodiedEnum {
        PLAIN,
        WITH_BODY {
            @Override
            public String toString() {
                CALLS.incrementAndGet();
                return leakValues();
            }
        }
    }

    static final class ReturningDecimal extends BigDecimal {
        private static final long serialVersionUID = 1L;

        ReturningDecimal() {
            super("1");
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return leakValues();
        }

        @Override
        public int hashCode() {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            CALLS.incrementAndGet();
            return false;
        }
    }

    static final class ThrowingDecimal extends BigDecimal {
        private static final long serialVersionUID = 1L;

        ThrowingDecimal() {
            super("1");
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            throw new IllegalStateException("decimal " + leakValues());
        }
    }

    static final class ReturningFile extends File {
        private static final long serialVersionUID = 1L;

        ReturningFile() {
            super("plain");
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return leakValues();
        }

        @Override
        public String getPath() {
            CALLS.incrementAndGet();
            return leakValues();
        }
    }

    static final class ThrowingFile extends File {
        private static final long serialVersionUID = 1L;

        ThrowingFile() {
            super("plain");
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            throw new IllegalStateException("file " + leakValues());
        }
    }

    static final class ReturningSocketAddress extends InetSocketAddress {
        private static final long serialVersionUID = 1L;

        ReturningSocketAddress() {
            super(0);
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            return leakValues();
        }
    }

    static final class ThrowingSocketAddress extends InetSocketAddress {
        private static final long serialVersionUID = 1L;

        ThrowingSocketAddress() {
            super(0);
        }

        @Override
        public String toString() {
            CALLS.incrementAndGet();
            throw new IllegalStateException("address " + leakValues());
        }
    }

    /**
     * A {@code Path} implemented by hand through a dynamic proxy: every method call is counted; {@code toString()}
     * would return the values (or, {@code throwing}, throw an exception holding them), every other method throws.
     */
    private static Path countingPath(boolean throwing) {
        return (Path) Proxy.newProxyInstance(
                Path.class.getClassLoader(), new Class<?>[] {Path.class}, (proxy, method, arguments) -> {
                    CALLS.incrementAndGet();
                    if (throwing && method.getName().equals("toString")) {
                        throw new IllegalStateException("path toString " + leakValues());
                    }
                    return switch (method.getName()) {
                        case "toString" -> leakValues();
                        case "hashCode" -> 1;
                        case "equals" -> false;
                        default -> throw new IllegalStateException("path " + leakValues());
                    };
                });
    }

    /** A stream handler whose rendering of a URL would return the values; every call is counted. */
    static final class CountingHandler extends URLStreamHandler {
        @Override
        protected URLConnection openConnection(URL url) {
            CALLS.incrementAndGet();
            throw new IllegalStateException("open " + leakValues());
        }

        @Override
        protected String toExternalForm(URL url) {
            CALLS.incrementAndGet();
            return leakValues();
        }

        @Override
        protected int hashCode(URL url) {
            CALLS.incrementAndGet();
            return 1;
        }

        @Override
        protected boolean equals(URL first, URL second) {
            CALLS.incrementAndGet();
            return false;
        }
    }

    /** A hand-written character sequence whose methods would return the values; every call is counted. */
    private static CharSequence countingSequence() {
        return new CharSequence() {
            @Override
            public int length() {
                CALLS.incrementAndGet();
                return leakValues().length();
            }

            @Override
            public char charAt(int index) {
                CALLS.incrementAndGet();
                return leakValues().charAt(index);
            }

            @Override
            public CharSequence subSequence(int start, int end) {
                CALLS.incrementAndGet();
                return leakValues().subSequence(start, end);
            }

            @Override
            public String toString() {
                CALLS.incrementAndGet();
                return leakValues();
            }
        };
    }

    /** Standard output and standard error captured while {@code action} runs. */
    record Captured(String out, String err) {
        static Captured during(Runnable action) {
            PrintStream originalOut = System.out;
            PrintStream originalErr = System.err;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            try {
                System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
                System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
                action.run();
            } finally {
                System.setOut(originalOut);
                System.setErr(originalErr);
            }
            return new Captured(out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        }
    }
}
