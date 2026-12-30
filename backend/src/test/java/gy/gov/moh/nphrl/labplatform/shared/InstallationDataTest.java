package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException;
import gy.gov.moh.nphrl.labplatform.shared.internal.ReviewedSources;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.env.RandomValuePropertySource;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor;
import org.springframework.core.env.CompositePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockServletConfig;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.ServletConfigPropertySource;
import org.springframework.web.context.support.ServletContextPropertySource;

/**
 * What an installation is and which starts are refused (main-application plan, section 5d, steps M4.31 to M4.33f), on a
 * plain environment. The refusals' texts are written out here, not read from the constants they pin. Profiles are given as a
 * comma-separated list, empty for none; a setting of {@code null} is an absent one.
 */
class InstallationDataTest {

    private static final String MALFORMED = "labplatform.data.installation must be exactly real or synthetic.";
    private static final String MALFORMED_ACTION =
            "Look in the configuration files, the environment variables and the start command, also for a value that"
                    + " another one overrides. If this installation holds real data, change the value to real, and start"
                    + " without dev, demo or ci. Remove it only if all the data is made up, and then start with the dev,"
                    + " demo or ci profile and without prod. The setting is one word under exactly this name: not a list,"
                    + " and nothing added after the name. If you are not sure, treat the data as real: do not start with"
                    + " dev, demo or ci until you know.";

    private static final String SOURCES_DISAGREE =
            "labplatform.data.installation is set in more than one place, and the places do not agree: one says real,"
                    + " another says synthetic.";
    private static final String SOURCES_DISAGREE_ACTION =
            "Look in the configuration files, the environment variables and the start command. If this installation holds"
                    + " real data, remove the setting wherever it says synthetic, and start with the prod profile, or with"
                    + " real and without dev, demo or ci. If all its data is made up, remove the setting everywhere and"
                    + " start with the dev, demo or ci profile and without prod. If you are not sure, treat the data as"
                    + " real: do not start with dev, demo or ci until you know.";

    private static final String PROD_CONTRADICTED =
            "The prod profile makes this a real installation, but labplatform.data.installation says synthetic.";
    private static final String PROD_CONTRADICTED_ACTION =
            "If this installation holds real data, remove the setting or make it real. If its data is made up, start it"
                    + " with the dev, demo or ci profile and without prod.";

    private static final String SYNTHETIC_PROFILE_CONTRADICTED =
            "The dev, demo or ci profile makes this a synthetic installation, but labplatform.data.installation says"
                    + " real.";
    private static final String SYNTHETIC_PROFILE_CONTRADICTED_ACTION =
            "If this installation holds real data, start it with the prod profile and without dev, demo or ci. Remove"
                    + " the setting only if all its data is made up.";

    private static final String SYNTHETIC_OUTSIDE_TESTS =
            "Outside the tests, labplatform.data.installation=synthetic is accepted only with the dev, demo or ci"
                    + " profile.";
    private static final String SYNTHETIC_OUTSIDE_TESTS_ACTION =
            "For made-up data, start with the dev, demo or ci profile; for real data, start with the prod profile.";

    private static final String NOT_STATED =
            "This installation has not stated whether it holds real or synthetic data.";
    private static final String NOT_STATED_ACTION =
            "For real data, start with the prod profile or set labplatform.data.installation to real; for made-up data,"
                    + " start with the dev, demo or ci profile.";

    private static final String UNKNOWN_SOURCE =
            "The configuration holds a source this version cannot read with certainty, so what"
                    + " labplatform.data.installation says cannot be established.";
    private static final String UNKNOWN_SOURCE_ACTION =
            "The setting itself need not be wrong, and changing it or the profile does not settle this. Do not start this"
                    + " version here, whether the data is real or made up. Report it to whoever maintains the platform, and"
                    + " say what changed last, by name only and never with a value: a new version, a library, the server it"
                    + " runs in, a start option. If this is a first installation and nothing changed, say that, and where it"
                    + " runs. It starts again once that change is undone or the source has been reviewed.";

    private static final String JSON_GIVEN_TWICE =
            "The configuration gives spring.application.json (SPRING_APPLICATION_JSON) more than once. Only one of them is"
                    + " opened, so what labplatform.data.installation says cannot be established.";
    private static final String JSON_GIVEN_TWICE_ACTION =
            "Look in the configuration files, the environment variables and the start command. Read each one before you"
                    + " remove it: if any says real, treat the data as real. Keep one JSON setting at most, and state"
                    + " labplatform.data.installation outside it, as a setting of its own. If this installation holds real"
                    + " data, start it with the prod profile, or with real and without dev, demo or ci. If all its data is"
                    + " made up, start it with the dev, demo or ci profile and without prod. If you are not sure, treat the"
                    + " data as real: do not start with dev, demo or ci until you know.";

    // ---- what the profiles decide ----

    @Test
    void prodIsReal() {
        assertThat(provenance("prod", null)).isSameAs(Provenance.REAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod,dev", "prod,ci"})
    void prodBesideASyntheticProfileIsReal(String profiles) {
        assertThat(provenance(profiles, null)).isSameAs(Provenance.REAL);
    }

    @ParameterizedTest
    @CsvSource({"dev,", "demo,", "ci,", "dev,synthetic", "demo,synthetic", "ci,synthetic"})
    void devDemoAndCiAreSyntheticWithOrWithoutTheSettingThatAgrees(String profile, String setting) {
        assertThat(provenance(profile, setting)).isSameAs(Provenance.SYNTHETIC);
    }

    /** As {@code spring.profiles.default=prod} with no active profile. */
    @Test
    void prodAsTheDefaultProfileIsReal() {
        MockEnvironment environment = new MockEnvironment();
        environment.setDefaultProfiles("prod");

        assertThat(new InstallationData(environment).provenance()).isSameAs(Provenance.REAL);
    }

    // ---- what the setting decides ----

    @Test
    void testTakesTheWordReal() {
        assertThat(provenance("test", "real")).isSameAs(Provenance.REAL);
    }

    @Test
    void testTakesTheWordSynthetic() {
        assertThat(provenance("test", "synthetic")).isSameAs(Provenance.SYNTHETIC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod"})
    void theWordRealIsRealWithNoProfileAndWithProd(String profiles) {
        assertThat(provenance(profiles, "real")).isSameAs(Provenance.REAL);
    }

    // ---- what is refused ----

    @Test
    void syntheticWithNoProfileIsRefused() {
        assertRefused("", "synthetic", SYNTHETIC_OUTSIDE_TESTS, SYNTHETIC_OUTSIDE_TESTS_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test", "staging"})
    void nothingStatedIsRefused(String profiles) {
        assertRefused(profiles, null, NOT_STATED, NOT_STATED_ACTION);
    }

    static Stream<Arguments> malformed() {
        return Stream.of("", "prod", "ci")
                .flatMap(profiles ->
                        Stream.of("Real", " real", "true", "").map(setting -> Arguments.of(profiles, setting)));
    }

    @ParameterizedTest(name = "[{0}] with [{1}]")
    @MethodSource("malformed")
    void anythingButTheTwoWordsIsRefusedWhateverTheProfile(String profiles, String setting) {
        assertRefused(profiles, setting, MALFORMED, MALFORMED_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,ci,test"})
    void syntheticContradictsProd(String profiles) {
        assertRefused(profiles, "synthetic", PROD_CONTRADICTED, PROD_CONTRADICTED_ACTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ci", "dev,test"})
    void realContradictsASyntheticProfile(String profiles) {
        assertRefused(profiles, "real", SYNTHETIC_PROFILE_CONTRADICTED, SYNTHETIC_PROFILE_CONTRADICTED_ACTION);
    }

    // ---- more than one statement (step M4.33e): sources of the environment's own, the strongest first ----

    static Stream<Arguments> disagreeing() {
        return Stream.of("", "prod", "dev", "demo", "ci", "test", "test,prod,ci")
                .flatMap(profiles -> Stream.of(
                        Arguments.of(profiles, List.of("real", "synthetic")),
                        Arguments.of(profiles, List.of("synthetic", "real"))));
    }

    /** {@code test} is no exception: a word the tests' own profile accepts disagrees like any other. */
    @ParameterizedTest(name = "[{0}] with {1}")
    @MethodSource("disagreeing")
    void twoSourcesWithDifferentWordsAreRefusedWhateverTheProfile(String profiles, List<String> words) {
        assertRefused(environment(profiles, saying(words)), SOURCES_DISAGREE, SOURCES_DISAGREE_ACTION);
    }

    @Test
    void theWeakestOfThreeSourcesIsReadToo() {
        assertRefused(
                environment("ci", saying(List.of("synthetic", "synthetic", "real"))),
                SOURCES_DISAGREE,
                SOURCES_DISAGREE_ACTION);
    }

    @Test
    void theSameWordTwiceIsNoDisagreement() {
        assertThat(new InstallationData(environment("", saying(List.of("real", "real")))).provenance())
                .isSameAs(Provenance.REAL);
        assertThat(new InstallationData(environment("ci", saying(List.of("synthetic", "synthetic")))).provenance())
                .isSameAs(Provenance.SYNTHETIC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Real", ""})
    void aMalformedWordIsRefusedThoughAStrongerSourceHidesIt(String hidden) {
        assertRefused(environment("ci", saying(List.of("synthetic", hidden))), MALFORMED, MALFORMED_ACTION);
    }

    /** Whatever they hold: a list, a nested key, and a name with something added, each the only statement there is. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "labplatform.data.installation[0]",
                "labplatform.data.installation.x",
                "LABPLATFORM_DATA_INSTALLATION_FILE"
            })
    void aNameThatGoesOnAfterTheSettingIsRefused(String name) {
        assertRefused(environment("ci", source("weak", name, "synthetic")), MALFORMED, MALFORMED_ACTION);
    }

    /** A Turkish machine makes another letter of a capital I, which a careless reading of the names would lose. */
    @Test
    void theVariablesSpellingInAFileIsReadWhateverTheMachinesLanguage() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertRefused(
                    environment("ci", source("weak", "LABPLATFORM_DATA_INSTALLATION", "real")),
                    SYNTHETIC_PROFILE_CONTRADICTED,
                    SYNTHETIC_PROFILE_CONTRADICTED_ACTION);
        } finally {
            Locale.setDefault(before);
        }
    }

    /** A placeholder states the word it gives here: its default counts only while its own setting is absent. */
    @Test
    void aPlaceholderStatesTheWordItResolvesTo() {
        PropertySource<?> strong = source("strong", "labplatform.data.installation", "synthetic");
        PropertySource<?> weak = source("weak", "labplatform.data.installation", "${test.kind:real}");

        assertRefused(environment("ci", strong, weak), SOURCES_DISAGREE, SOURCES_DISAGREE_ACTION);
        assertThat(new InstallationData(environment("ci", strong, weak, source("kind", "test.kind", "synthetic")))
                        .provenance())
                .isSameAs(Provenance.SYNTHETIC);
    }

    /** {@link #assertRefused} pins the message to the fixed text and the cause to none, so the name is nowhere. */
    @Test
    void aHiddenPlaceholderThatCannotBeResolvedIsMalformedAndNeverNamed() {
        assertRefused(
                environment("ci", saying(List.of("synthetic", "${SENTINEL-installation-hidden}"))),
                MALFORMED,
                MALFORMED_ACTION);
    }

    // ---- sources that are not plain ones of a reviewed kind (step M4.33f): each weaker than one that says synthetic
    // ----

    private static final String SETTING = "labplatform.data.installation";
    private static final String VARIABLE = "LABPLATFORM_DATA_INSTALLATION";

    /** A composite shows its first child's word and hides the second's. */
    @Test
    void aSourceThatHoldsOthersIsRefusedAlsoWhenItIsEmpty() {
        CompositePropertySource composite = new CompositePropertySource("composite");
        composite.addPropertySource(source("first", SETTING, "synthetic"));
        composite.addPropertySource(source("second", SETTING, "real"));

        assertUnknown(composite);
        assertUnknown(new CompositePropertySource("empty composite"));
    }

    /** Its entries leave out a stub of any kind, so there is nothing in them to show what it hides. */
    @Test
    void anotherEnvironmentsAdapterIsRefused() {
        PropertySource<?> foreign = adapterOf(new HoldingStub());
        assertThat((Iterable<?>) foreign.getSource()).as("its entries").isEmpty();

        assertUnknown(foreign);
    }

    /** The two lists hold sources of the same names in the same order, equal to Spring; only the objects differ. */
    @Test
    void anotherEnvironmentsAdapterIsRefusedThoughItsSourcesHaveTheSameNames() {
        PropertySource<?> foreign = adapterOf(source("a", SETTING, "synthetic"), source("b", SETTING, "real"));
        MockEnvironment environment = bare("ci");
        environment.getPropertySources().addLast(foreign);
        environment.getPropertySources().addLast(source("a", SETTING, "synthetic"));
        environment.getPropertySources().addLast(source("b", SETTING, "synthetic"));

        assertRefused(environment, UNKNOWN_SOURCE, UNKNOWN_SOURCE_ACTION);
    }

    /** The control: this environment's own adapter, before the same two sources, is known and passed over. */
    @Test
    void theEnvironmentsOwnAdapterIsPassedOver() {
        MockEnvironment environment = bare("ci");
        environment.getPropertySources().addLast(source("a", SETTING, "synthetic"));
        environment.getPropertySources().addLast(new RandomValuePropertySource());
        environment.getPropertySources().addLast(new PropertySource.StubPropertySource("kept place"));
        environment.getPropertySources().addLast(source("b", SETTING, "synthetic"));
        ConfigurationPropertySources.attach(environment);

        assertThat(new InstallationData(environment).provenance()).isSameAs(Provenance.SYNTHETIC);
    }

    /**
     * Its entries are exactly this environment's sources; its name alone is not Spring Boot's. No code outside the library
     * can make one, so this case calls the hidden constructor.
     */
    @Test
    void anAdapterOfAnotherNameIsRefused() throws ReflectiveOperationException {
        MockEnvironment environment = bare("ci");
        environment.getPropertySources().addLast(source("a", SETTING, "synthetic"));
        environment
                .getPropertySources()
                .addFirst(adapterNamed(
                        "another name", ConfigurationPropertySources.from(environment.getPropertySources())));

        assertRefused(environment, UNKNOWN_SOURCE, UNKNOWN_SOURCE_ACTION);
    }

    /** The environment's own adapter stands behind it and would pass; there may be only one. */
    @Test
    void aForeignAdapterBeforeTheEnvironmentsOwnIsRefused() throws ReflectiveOperationException {
        PropertySource<?> foreign = adapterOf(source("hidden", SETTING, "real"));
        MockEnvironment environment = bare("ci");
        environment.getPropertySources().addLast(source("a", SETTING, "synthetic"));
        ConfigurationPropertySources.attach(environment);
        environment.getPropertySources().addFirst(adapterNamed("foreign", foreign.getSource()));
        environment.getPropertySources().addFirst(source("strongest", SETTING, "synthetic"));

        assertRefused(environment, UNKNOWN_SOURCE, UNKNOWN_SOURCE_ACTION);
    }

    /** An environment that answers but does not show its sources: what a weaker one says cannot be read. */
    @Test
    void anEnvironmentThatDoesNotShowItsSourcesIsRefused() {
        Environment behind = environment("ci", source("strong", SETTING, "synthetic"), source("weak", SETTING, "real"));
        Environment closed = (Environment) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Environment.class},
                (proxy, method, arguments) -> method.invoke(behind, arguments));

        assertRefused(closed, UNKNOWN_SOURCE, UNKNOWN_SOURCE_ACTION);
    }

    /** It lists a statement and answers for the variable's spelling with another word: the answer must be a listed one. */
    @Test
    void aCommandLineThatAnswersOtherwiseThanItListsIsRefused() {
        SimpleCommandLinePropertySource commandLine =
                new SimpleCommandLinePropertySource("--labplatform.data.installation=synthetic", "real");
        commandLine.setNonOptionArgsPropertyName(VARIABLE);
        assertThat(commandLine.getProperty(SETTING)).isEqualTo("synthetic");

        assertRefused(environment("ci", commandLine), UNKNOWN_SOURCE, UNKNOWN_SOURCE_ACTION);
    }

    @Test
    void aSubclassOfAKindThatHoldsNothingIsRefused() {
        assertUnknown(new HoldingStub());
    }

    @Test
    void anUnknownKindIsRefusedWhateverItHolds() {
        assertUnknown(new Unlisted("unlisted", Map.of(VARIABLE, "real")));
        assertUnknown(new Unlisted("unlisted", Map.of()));
    }

    /** The arguments without {@code --} are answered under a name anyone can set, and never listed. */
    @ParameterizedTest
    @ValueSource(strings = {SETTING, VARIABLE})
    void aCommandLineThatAnswersForWhatItDoesNotListIsRefused(String nameOfTheArgumentsWithoutDashes) {
        SimpleCommandLinePropertySource commandLine = new SimpleCommandLinePropertySource("real");
        commandLine.setNonOptionArgsPropertyName(nameOfTheArgumentsWithoutDashes);

        assertUnknown(commandLine);
    }

    /** Makes a source of one kind holding one setting. */
    private interface Kind {
        PropertySource<?> holding(Path folder, String key, String value) throws IOException;
    }

    /**
     * Every kind that is read and that a test can make. The other three have no constructor a test can reach: the
     * application's own name and version, and two of the test libraries'; the suite's starts hold them.
     */
    static Stream<Arguments> kindsThatAreRead() {
        return Stream.of(
                Arguments.of("PropertiesPropertySource", (Kind) (folder, key, value) -> {
                    Properties properties = new Properties();
                    properties.setProperty(key, value);
                    return new PropertiesPropertySource("weak", properties);
                }),
                Arguments.of("SystemEnvironmentPropertySource", (Kind)
                        (folder, key, value) -> new SystemEnvironmentPropertySource("weak", Map.of(key, value))),
                Arguments.of(
                        "SystemEnvironmentPropertySourceEnvironmentPostProcessor$OriginAwareSystemEnvironmentPropertySource",
                        (Kind) (folder, key, value) -> {
                            MockEnvironment made = bare("");
                            made.getPropertySources()
                                    .addLast(new SystemEnvironmentPropertySource(
                                            "systemEnvironment", Map.of(key, value)));
                            new SystemEnvironmentPropertySourceEnvironmentPostProcessor()
                                    .postProcessEnvironment(made, new SpringApplication());
                            return made.getPropertySources().get("systemEnvironment");
                        }),
                Arguments.of("SimpleCommandLinePropertySource", (Kind) (folder, key, value) ->
                        new SimpleCommandLinePropertySource("weak", new String[] {"--" + key + "=" + value})),
                Arguments.of("SpringApplicationJsonEnvironmentPostProcessor$JsonPropertySource", (Kind)
                        (folder, key, value) -> {
                            MockEnvironment made = bare("");
                            made.getPropertySources()
                                    .addLast(source(
                                            "json", "spring.application.json", "{\"" + key + "\":\"" + value + "\"}"));
                            new SpringApplicationJsonEnvironmentPostProcessor()
                                    .postProcessEnvironment(made, new SpringApplication());
                            return made.getPropertySources().get("spring.application.json");
                        }),
                Arguments.of("OriginTrackedMapPropertySource", (Kind)
                        (folder, key, value) -> new OriginTrackedMapPropertySource("weak", Map.of(key, value))),
                Arguments.of("ConfigTreePropertySource", (Kind) (folder, key, value) -> {
                    Path tree = Files.createTempDirectory(folder, "tree");
                    Files.writeString(tree.resolve(key), value);
                    return new ConfigTreePropertySource("weak", tree);
                }),
                Arguments.of("DefaultPropertiesPropertySource", (Kind)
                        (folder, key, value) -> new DefaultPropertiesPropertySource(Map.of(key, value))),
                Arguments.of("MapPropertySource", (Kind) (folder, key, value) -> source("weak", key, value)),
                Arguments.of("ResourcePropertySource", (Kind) (folder, key, value) -> new ResourcePropertySource(
                        "weak", new ByteArrayResource((key + "=" + value).getBytes(StandardCharsets.ISO_8859_1)))),
                Arguments.of("ServletContextPropertySource", (Kind) (folder, key, value) -> {
                    MockServletContext context = new MockServletContext();
                    context.addInitParameter(key, value);
                    return new ServletContextPropertySource("weak", context);
                }),
                Arguments.of("ServletConfigPropertySource", (Kind) (folder, key, value) -> {
                    MockServletConfig config = new MockServletConfig();
                    config.addInitParameter(key, value);
                    return new ServletConfigPropertySource("weak", config);
                }),
                Arguments.of("MockPropertySource", (Kind)
                        (folder, key, value) -> new MockPropertySource("weak").withProperty(key, value)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("kindsThatAreRead")
    void aPlainKindIsAcceptedAndReallyRead(String kind, Kind making, @TempDir Path folder) throws IOException {
        PropertySource<?> silent = making.holding(folder, "zz.other", "x");
        assertThat(silent.getClass().getName()).endsWith("." + kind);

        assertThat(new InstallationData(environment("ci", source("strong", SETTING, "synthetic"), silent)).provenance())
                .isSameAs(Provenance.SYNTHETIC);
        assertRefused(
                environment("ci", making.holding(folder, SETTING, "real")),
                SYNTHETIC_PROFILE_CONTRADICTED,
                SYNTHETIC_PROFILE_CONTRADICTED_ACTION);
    }

    /**
     * The three lists, written out: a kind added or taken away is red until this copy is changed too, in a reviewed
     * change ({@link ReviewedSources} says what a new entry needs).
     */
    @Test
    void theReviewedKindsAreExactlyThese() throws ClassNotFoundException {
        assertThat(ReviewedSources.READ)
                .containsExactlyInAnyOrder(
                        "org.springframework.core.env.PropertiesPropertySource",
                        "org.springframework.core.env.SystemEnvironmentPropertySource",
                        "org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor$OriginAwareSystemEnvironmentPropertySource",
                        "org.springframework.core.env.SimpleCommandLinePropertySource",
                        "org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor$JsonPropertySource",
                        "org.springframework.boot.env.OriginTrackedMapPropertySource",
                        "org.springframework.boot.env.ConfigTreePropertySource",
                        "org.springframework.boot.ApplicationInfoPropertySource",
                        "org.springframework.boot.env.DefaultPropertiesPropertySource",
                        "org.springframework.core.env.MapPropertySource",
                        "org.springframework.core.io.support.ResourcePropertySource",
                        "org.springframework.web.context.support.ServletContextPropertySource",
                        "org.springframework.web.context.support.ServletConfigPropertySource",
                        "org.springframework.test.context.support.DynamicValuesPropertySource",
                        "org.springframework.mock.env.MockPropertySource",
                        "org.springframework.boot.test.context.AnnotationsPropertySource");
        assertThat(ReviewedSources.ADAPTER)
                .containsExactly(
                        "org.springframework.boot.context.properties.source.ConfigurationPropertySourcesPropertySource");
        assertThat(ReviewedSources.HOLD_NOTHING)
                .containsExactlyInAnyOrder(
                        "org.springframework.boot.env.RandomValuePropertySource",
                        "org.springframework.core.env.PropertySource$StubPropertySource");

        List<String> all = Stream.of(ReviewedSources.READ, ReviewedSources.ADAPTER, ReviewedSources.HOLD_NOTHING)
                .flatMap(List::stream)
                .toList();
        assertThat(all).doesNotHaveDuplicates();
        for (String name : all) {
            assertThat(PropertySource.class).as(name).isAssignableFrom(Class.forName(name));
        }
    }

    // ---- JSON settings (review round 1 of the unit): Spring Boot opens the first text alone ----

    private static final String JSON = "spring.application.json";
    private static final String JSON_VARIABLE = "SPRING_APPLICATION_JSON";
    private static final String SAYS_REAL = "{\"labplatform\":{\"data\":{\"installation\":\"real\"}}}";
    private static final String SAYS_NOTHING = "{\"zz\":{\"other\":\"x\"}}";

    static Stream<Arguments> jsonGivenTwice() {
        return Stream.of(
                Arguments.of(
                        "the weaker says real",
                        List.of(source("strong", JSON, SAYS_NOTHING), source("weak", JSON_VARIABLE, SAYS_REAL))),
                Arguments.of(
                        "neither says anything of the setting",
                        List.of(source("strong", JSON, SAYS_NOTHING), source("weak", JSON, SAYS_NOTHING))),
                Arguments.of(
                        "both names in one source",
                        List.of(new MapPropertySource("one", Map.of(JSON, SAYS_NOTHING, JSON_VARIABLE, SAYS_REAL)))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonGivenTwice")
    void aSecondJsonSettingIsRefused(String how, List<PropertySource<?>> sources) {
        assertRefused(
                environment("ci", sources.toArray(PropertySource<?>[]::new)),
                JSON_GIVEN_TWICE,
                JSON_GIVEN_TWICE_ACTION);
    }

    /** As a deployment gives it when it blanks a variable: Spring Boot passes an empty text over and so does this. */
    @Test
    void anEmptyJsonSettingBesideOneIsNone() {
        Environment environment =
                environment("ci", source("strong", JSON, ""), source("weak", JSON_VARIABLE, SAYS_NOTHING));

        assertThat(new InstallationData(environment).provenance()).isSameAs(Provenance.SYNTHETIC);
    }

    /** Refused under {@code ci} beside a stronger source that says {@code synthetic}, whichever the source is. */
    private static void assertUnknown(PropertySource<?> weaker) {
        assertRefused(
                environment("ci", source("strong", SETTING, "synthetic"), weaker),
                UNKNOWN_SOURCE,
                UNKNOWN_SOURCE_ACTION);
    }

    /** Spring Boot's own first source as it stands in another environment that holds {@code sources} alone. */
    private static PropertySource<?> adapterOf(PropertySource<?>... sources) {
        MockEnvironment other = bare("");
        for (PropertySource<?> source : sources) {
            other.getPropertySources().addLast(source);
        }
        ConfigurationPropertySources.attach(other);
        return other.getPropertySources().iterator().next();
    }

    /** Spring Boot's own first source under a name of the test's choosing, which only its hidden constructor gives. */
    private static PropertySource<?> adapterNamed(String name, Object entries) throws ReflectiveOperationException {
        Constructor<?> constructor =
                Class.forName(ReviewedSources.ADAPTER.getFirst()).getDeclaredConstructor(String.class, Iterable.class);
        constructor.setAccessible(true);
        return (PropertySource<?>) constructor.newInstance(name, entries);
    }

    /** An environment that holds no source at all, not even the mock's own. */
    private static MockEnvironment bare(String profiles) {
        MockEnvironment environment = running(profiles);
        environment.getPropertySources().remove(MockPropertySource.MOCK_PROPERTIES_PROPERTY_SOURCE_NAME);
        return environment;
    }

    /** A kept place that holds the word and answers nothing. */
    private static final class HoldingStub extends PropertySource.StubPropertySource {
        @SuppressWarnings("unused")
        private final String held = "real";

        HoldingStub() {
            super("holding stub");
        }
    }

    /** A source that cannot list its names and hands every question to a map. */
    private static final class Unlisted extends PropertySource<Map<String, Object>> {
        Unlisted(String name, Map<String, Object> source) {
            super(name, source);
        }

        @Override
        public Object getProperty(String name) {
            return getSource().get(name);
        }
    }

    // ---- the import ----

    static Stream<Arguments> installationsWithoutTest() {
        List<String> settings = Arrays.asList(null, "real", "synthetic");
        return Stream.of("", "prod", "dev", "demo", "ci", "prod,ci", "staging")
                .flatMap(profiles -> settings.stream().map(setting -> Arguments.of(profiles, setting)));
    }

    /**
     * The import still decides a load's flag from the profiles alone. In every installation that runs without the
     * {@code test} profile the two agree, or the installation does not start.
     */
    @ParameterizedTest(name = "[{0}] with [{1}]")
    @MethodSource("installationsWithoutTest")
    void aStartedInstallationAgreesWithTheImport(String profiles, String setting) {
        Environment environment = environment(profiles, setting);
        Provenance decided;
        try {
            decided = new InstallationData(environment).provenance();
        } catch (InstallationRefusedException refused) {
            return; // It does not start, so it loads nothing.
        }
        assertThat(decided).isSameAs(SyntheticProfiles.provenance(environment));
    }

    // ---- helpers ----

    private static Provenance provenance(String profiles, String setting) {
        return new InstallationData(environment(profiles, setting)).provenance();
    }

    /** The one place that sets active profiles; no environment of this class is ever handed to anything else. */
    private static MockEnvironment running(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
        return environment;
    }

    private static Environment environment(String profiles, String setting) {
        MockEnvironment environment = running(profiles);
        if (setting != null) {
            environment.setProperty("labplatform.data.installation", setting);
        }
        return environment;
    }

    /** An environment holding {@code sources}, the strongest first. */
    private static Environment environment(String profiles, PropertySource<?>... sources) {
        MockEnvironment environment = running(profiles);
        for (PropertySource<?> source : sources) {
            environment.getPropertySources().addLast(source);
        }
        return environment;
    }

    /** One source for each of {@code words}, in their order, each stating the setting with its word. */
    private static PropertySource<?>[] saying(List<String> words) {
        PropertySource<?>[] sources = new PropertySource<?>[words.size()];
        for (int i = 0; i < sources.length; i++) {
            sources[i] = source("source " + i, "labplatform.data.installation", words.get(i));
        }
        return sources;
    }

    private static PropertySource<?> source(String name, String key, String value) {
        return new MapPropertySource(name, Map.of(key, value));
    }

    private static void assertRefused(String profiles, String setting, String description, String action) {
        assertRefused(environment(profiles, setting), description, action);
    }

    private static void assertRefused(Environment environment, String description, String action) {
        Throwable refusal = catchThrowable(() -> new InstallationData(environment));

        assertThat(refusal).isInstanceOfSatisfying(InstallationRefusedException.class, refused -> {
            assertThat(refused.description()).isEqualTo(description);
            assertThat(refused.action()).isEqualTo(action);
            assertThat(refused).hasMessage(description).hasNoCause();
        });
    }
}
