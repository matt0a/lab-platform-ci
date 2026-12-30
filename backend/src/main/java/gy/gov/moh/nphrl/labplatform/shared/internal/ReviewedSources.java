package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedException.Reason;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.env.PropertySourceInfo;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.core.env.CommandLinePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.util.StringUtils;

/**
 * The kinds of configuration source this application reads what the installation holds from, and that reading
 * (main-application plan, section 5d, steps M4.33f and M4.33g; register item 176). Deny by default: a source can hold
 * others and show one of them, can answer "nothing" while it holds the setting in another spelling, or can answer for a
 * name it does not list. So nothing is opened, no source's own list of names is taken on trust, and any source that is
 * not on the lists below refuses the start ({@link Reason#UNKNOWN_SOURCE}), whatever the profile and whether or not it
 * says anything.
 *
 * <p><b>The lists.</b> A source is known by its exact class, since a subclass can change which names it lists and what it
 * answers, and by that class's name, since several are not public and three belong to the test libraries. Those three
 * occur only where those libraries are on the class path, and are read like any other.
 *
 * <p><b>A source with a prefix refuses the start too</b> (step M4.33g), whatever it says. Spring Boot can be told to read
 * a source under one ({@code SpringApplication.setEnvironmentPrefix}): with the prefix {@code my} the variable
 * {@code MY_LABPLATFORM_DATA_INSTALLATION} is this setting, and neither a reduced name nor a spelling the source is asked
 * for would show it. This application sets none.
 *
 * <p><b>Two JSON settings refuse the start</b> ({@link Reason#JSON_GIVEN_TWICE}), whatever they say. Spring Boot opens
 * one text only, the first it finds going from the strongest source to the weakest, under {@code spring.application.json}
 * and then {@code SPRING_APPLICATION_JSON} in each; the others stay a text nobody reads, and a word in one of them would
 * be hidden. So every name that reduces to that setting's counts, twice in one source as well as in two, and in a file,
 * where Spring Boot never opens one. An empty text is none, as it is to Spring Boot. (Given twice on one command line, the
 * two become one text, joined by a comma, and count once. Such a start is stopped by Spring Boot's JSON parser, which
 * refuses what follows the first text; that is the library's default, and no test here pins it.)
 *
 * <p><b>The setting typed without {@code --} is a malformed statement.</b> {@code labplatform.data.installation=real}, or
 * {@code -Dlabplatform.data.installation=real} after the jar, is to Spring an argument of no name, dropped without a word;
 * whoever typed it believes it stated. So the arguments without {@code --} are read too, and one that holds the
 * setting's name, reduced as every name is, refuses the start. Any other such argument is left alone.
 *
 * <p><b>What this costs, and it is intended.</b> A library upgrade that brings or renames a kind of source stops every
 * start until a person has read the new kind and put it on a list in a reviewed change. What a new entry needs: the class
 * read, for whether it holds other sources and whether it answers for a name it does not list; a case in
 * {@code InstallationDataTest} where a test can make one; the copy of the lists pinned in that test; and the privacy
 * reader named in the review. <b>The check is never switched off or loosened to get a start through.</b>
 *
 * <p><b>What the reading claims, and no more.</b> Every statement in the plain sources at the top level of this
 * application's environment is read, by each name the source lists and by the two spellings it is asked for; any other
 * source stops the start. It does not see:
 *
 * <ul>
 *   <li>what was settled before the guard ran: a default inside a placeholder, a placeholder's own setting stated twice, a
 *       file that was never loaded, two sources of one name (Spring keeps one), a value merged into a source;
 *   <li>a word inside a single JSON text that Spring Boot never opens, for example because it stands in a configuration
 *       file (the files are loaded after that text is looked for) or under a spelling Spring Boot does not ask for;
 *   <li>a source added after the guard: {@code InstallationData} reads again when the bean is built;
 *   <li>a source that holds the setting under a spelling it neither lists nor is asked for. That is no statement to Spring
 *       either, which reaches a setting only by its dotted name, by a name the source lists or, among the environment's
 *       variables, by forms of the variable that the source lists;
 *   <li>an option of the start command behind an argument without {@code --}, where code has first given those arguments
 *       the setting's own name ({@code setNonOptionArgsPropertyName}): the command line then answers with the argument for
 *       both, so an option {@code real} behind an argument {@code synthetic} is not seen, and neither is an argument that
 *       holds the setting's name. Nothing in this application gives them a name, and no start of this project passes such
 *       an argument.
 * </ul>
 *
 * <p><b>Typing mistakes it does not see either.</b> Each can hide a typed {@code real}, so that under a wrong profile
 * the start is accepted. They were named by the unit's second review and stay until a later step refuses them;
 * {@code ENVIRONMENT.md} says them as an operator meets them:
 *
 * <ul>
 *   <li>the setting inside or under another option of the start command: as the value of a container option typed after the
 *       image's name; with the two dashes and the {@code D} of a system property joined; two options inside one pair of
 *       quotes. The name is then another one, and the word stands in a value, which is not read for names;
 *   <li>a line that begins with {@code export} in a properties file: the key ends at the first space, so it is
 *       {@code export}, and the setting stands in its value;
 *   <li>a file of arguments named after the jar: only the Java launcher opens one, and only before it, so its content is in
 *       no source;
 *   <li>nested JSON typed without {@code --}, where another key stands between the parts of the setting's name;
 *   <li>the setting given as a servlet context parameter: when the guard runs, only the kept place is there;
 *   <li>any variable, while the system property {@code spring.getenv.ignore} is set: Spring then shows none of them, and
 *       the source looks like an empty one.
 * </ul>
 */
public final class ReviewedSources {

    /** (a) The plain kinds, each holding its own values: read. */
    public static final List<String> READ = List.of(
            // System properties.
            "org.springframework.core.env.PropertiesPropertySource",
            // The environment's variables; Spring Boot's kind takes the place of Spring's.
            "org.springframework.core.env.SystemEnvironmentPropertySource",
            "org.springframework.boot.support.SystemEnvironmentPropertySourceEnvironmentPostProcessor"
                    + "$OriginAwareSystemEnvironmentPropertySource",
            // The arguments.
            "org.springframework.core.env.SimpleCommandLinePropertySource",
            // SPRING_APPLICATION_JSON.
            "org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor$JsonPropertySource",
            // Every YAML and properties file: packaged, profile, mounted, imported.
            "org.springframework.boot.env.OriginTrackedMapPropertySource",
            // The mounted secrets folder; SecretsDirectoryGuard refuses this setting there first.
            "org.springframework.boot.env.ConfigTreePropertySource",
            // Every start; default properties where given.
            "org.springframework.boot.ApplicationInfoPropertySource",
            "org.springframework.boot.env.DefaultPropertiesPropertySource",
            // The developer tools' defaults; the tests' inlined and hand-made properties.
            "org.springframework.core.env.MapPropertySource",
            // A file an annotation names.
            "org.springframework.core.io.support.ResourcePropertySource",
            // A web application, once its servlet context exists.
            "org.springframework.web.context.support.ServletContextPropertySource",
            "org.springframework.web.context.support.ServletConfigPropertySource",
            // The test libraries.
            "org.springframework.test.context.support.DynamicValuesPropertySource",
            "org.springframework.mock.env.MockPropertySource",
            "org.springframework.boot.test.context.AnnotationsPropertySource");

    /**
     * (b) Spring Boot's own first source, which holds nothing and answers from the environment's own list: passed over,
     * once {@link #answersFor} has shown that it is this environment's list it answers from.
     */
    public static final List<String> ADAPTER =
            List.of("org.springframework.boot.context.properties.source.ConfigurationPropertySourcesPropertySource");

    /**
     * (c) Kinds that hold nothing for this setting: passed over. The random numbers answer only to names that begin with
     * {@code random.}; a stub is the place kept for a servlet context to come and always answers nothing.
     */
    public static final List<String> HOLD_NOTHING = List.of(
            "org.springframework.boot.env.RandomValuePropertySource",
            "org.springframework.core.env.PropertySource$StubPropertySource");

    private static final String ADAPTER_NAME = "configurationProperties";
    private static final String STUB = "org.springframework.core.env.PropertySource$StubPropertySource";

    private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^a-z0-9]");

    /**
     * One statement of the setting.
     *
     * @param plain whether its name is the setting's and nothing more; false for a list's entry, a nested key, a name
     *     with something added, or an argument that holds the name without {@code --} before it
     * @param value as the source gives it, its placeholders not resolved; null for such an argument, whose text is not
     *     handed on
     */
    public record Statement(boolean plain, Object value) {}

    private ReviewedSources() {}

    /**
     * Every statement of {@code setting} in {@code environment}'s own sources, strongest first. Every source is checked
     * before any is read, so nothing is judged in an environment that holds an unknown one.
     *
     * @throws InstallationRefusedException if a source is of no reviewed kind, or answers for what it does not list, or
     *     if there is more than one JSON setting
     */
    public static List<Statement> statements(Environment environment, String setting) {
        if (!(environment instanceof ConfigurableEnvironment configurable)) {
            throw unknown();
        }
        List<EnumerablePropertySource<?>> leaves = leaves(configurable);
        if (jsonTexts(leaves) > 1) {
            throw new InstallationRefusedException(Reason.JSON_GIVEN_TWICE);
        }
        List<Statement> statements = new ArrayList<>();
        for (EnumerablePropertySource<?> leaf : leaves) {
            statements.addAll(statements(leaf, setting));
        }
        return statements;
    }

    private static List<EnumerablePropertySource<?>> leaves(ConfigurableEnvironment environment) {
        List<EnumerablePropertySource<?>> leaves = new ArrayList<>();
        List<PropertySource<?>> behindTheAdapter = new ArrayList<>();
        PropertySource<?> adapter = null;
        for (PropertySource<?> source : environment.getPropertySources()) {
            String kind = source.getClass().getName();
            if (READ.contains(kind) && source instanceof EnumerablePropertySource<?> leaf) {
                if (hasPrefix(leaf)) {
                    throw unknown();
                }
                leaves.add(leaf);
                behindTheAdapter.add(leaf);
            } else if (ADAPTER.contains(kind) && adapter == null) {
                adapter = source;
            } else if (!HOLD_NOTHING.contains(kind)) {
                throw unknown();
            } else if (!STUB.equals(kind)) {
                behindTheAdapter.add(source);
            }
        }
        if (adapter != null && !answersFor(adapter, behindTheAdapter)) {
            throw unknown();
        }
        return leaves;
    }

    /** How many JSON settings that are not empty {@code leaves} list, each spelling in each source for itself. */
    private static long jsonTexts(List<EnumerablePropertySource<?>> leaves) {
        String wanted = reduced(SpringApplicationJsonEnvironmentPostProcessor.SPRING_APPLICATION_JSON_PROPERTY);
        return leaves.stream()
                .flatMap(leaf -> Stream.of(leaf.getPropertyNames())
                        .filter(name -> reduced(name).equals(wanted))
                        .map(leaf::getProperty))
                .filter(text -> text != null && !text.toString().isEmpty())
                .count();
    }

    /** An empty prefix, or one of spaces alone, is none, as it is to Spring Boot. */
    private static boolean hasPrefix(PropertySource<?> source) {
        return source instanceof PropertySourceInfo info && StringUtils.hasText(info.getPrefix());
    }

    /**
     * Whether {@code adapter} answers from this environment's list: it has Spring Boot's own name, and its entries stand
     * for exactly {@code sources}, <b>the same objects</b> in the same order ({@code ==}: Spring's sources are equal when
     * their names are). It keeps the list it wraps to itself, so its entries are what can be compared. They leave out
     * adapters and stubs and nothing else, so {@code sources} holds the random numbers and no stub. What a foreign adapter
     * leaves out can be reached through it by nobody, and every source of this environment has been checked by then.
     */
    private static boolean answersFor(PropertySource<?> adapter, List<PropertySource<?>> sources) {
        if (!ADAPTER_NAME.equals(adapter.getName()) || !(adapter.getSource() instanceof Iterable<?> entries)) {
            return false;
        }
        int position = 0;
        for (Object entry : entries) {
            if (position == sources.size()
                    || !(entry instanceof ConfigurationPropertySource known)
                    || known.getUnderlyingSource() != sources.get(position)) {
                return false;
            }
            position++;
        }
        return position == sources.size();
    }

    /**
     * Every name of {@code leaf} that states the setting, not the first: one source can hold two spellings. Then the leaf
     * is asked straight out for the dotted name and the variable's, and an answer must be the value of a statement it
     * lists. (Not "of that very name": the environment's source lists the variable and rightly answers for the dotted name
     * too.) A command line's arguments without {@code --} are answered under a name anyone can choose, never listed.
     */
    private static List<Statement> statements(EnumerablePropertySource<?> leaf, String setting) {
        String wanted = reduced(setting);
        List<Statement> statements = new ArrayList<>();
        for (String name : leaf.getPropertyNames()) {
            String reduced = reduced(name);
            if (reduced.startsWith(wanted)) {
                statements.add(new Statement(reduced.equals(wanted), leaf.getProperty(name)));
            }
        }
        if (leaf instanceof CommandLinePropertySource<?>
                && reduced(String.valueOf(
                                leaf.getProperty(CommandLinePropertySource.DEFAULT_NON_OPTION_ARGS_PROPERTY_NAME)))
                        .contains(wanted)) {
            statements.add(new Statement(false, null));
        }
        for (String spelling : List.of(setting, setting.toUpperCase(Locale.ROOT).replace('.', '_'))) {
            Object answer = leaf.getProperty(spelling);
            if (answer != null
                    && statements.stream()
                            .noneMatch(statement -> statement.plain()
                                    && String.valueOf(statement.value()).equals(String.valueOf(answer)))) {
                throw unknown();
            }
        }
        return statements;
    }

    /**
     * A name in lower case, its letters {@code a} to {@code z} and digits alone. Digits stay, so that a list's entry is
     * told from the setting. The locale is fixed: a Turkish one would turn the variable's {@code I} into another letter,
     * which would then be dropped, and the variable would go unseen.
     */
    private static String reduced(String name) {
        return NOT_LETTER_OR_DIGIT.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    private static InstallationRefusedException unknown() {
        return new InstallationRefusedException(Reason.UNKNOWN_SOURCE);
    }
}
