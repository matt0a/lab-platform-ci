package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;

/**
 * Turns a configuration file that cannot be read as YAML into Spring Boot's "APPLICATION FAILED TO START" report
 * (main-application plan, Amendment 22, change (d), step M2.6q). Without it the operator would see class names only:
 * the start fails while its configuration loads, under the first logging configuration, which withholds every
 * exception's message.
 *
 * <p>SnakeYAML's {@link MarkedYAMLException} (the scanner's, the parser's, the composer's and the constructor's, a
 * duplicate key among them) reaches Spring Boot's failure report as itself (fact 9). Its message holds a snippet of the
 * offending line ({@code Mark.toString()}), and its problem wording can quote a character or a key. So this analyzer
 * reads only the exception's class name and its problem mark's line and column (0-based in SnakeYAML, printed from 1).
 * It never calls {@code getMessage()}, {@code getProblem()}, {@code getContext()}, nor the mark's {@code toString()} or
 * snippet. It cannot name the file: SnakeYAML's stream is named {@code 'reader'} (fact 9); naming it would need a
 * property source loader of the application's own ({@code docs/DEFERRED.md}, item 50).
 *
 * <p>Registered in {@code META-INF/spring.factories}. No order of its own: no analyzer of Spring Boot's handles a
 * SnakeYAML exception.
 */
@Order(FailureAnalyzerOrder.SPECIFIC)
class YamlSyntaxFailureAnalyzer extends AbstractFailureAnalyzer<MarkedYAMLException> {

    /**
     * What the operator should do: the files Spring Boot reads. Both extensions its YAML loader reads (yaml and yml,
     * {@code YamlPropertySourceLoader}), and the name, which another configuration name replaces (code review of
     * M2-U2c, round 1, suggestion 1; said in words, without the setting's key).
     */
    static final String ACTION = "Correct the YAML of the configuration files the application reads:"
            + " application.yaml or application.yml and, for each active profile, application-<profile>.yaml or"
            + " application-<profile>.yml, in the application itself (at its root and in its config/ folder) and in the"
            + " folders Spring Boot looks in next to it (./, ./config/ and each folder directly under ./config/), and"
            + " any file named by spring.config.import, spring.config.location or spring.config.additional-location."
            + " If another configuration name is set in place of application, the files carry that name instead."
            + " The line and column are those of the file that could not be read.";

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, MarkedYAMLException cause) {
        return new FailureAnalysis(description(cause), ACTION, cause);
    }

    /** The fixed description: the exception's simple class name and, when SnakeYAML gives one, the line and column. */
    static String description(MarkedYAMLException cause) {
        Mark mark = cause.getProblemMark() != null ? cause.getProblemMark() : cause.getContextMark();
        String where = mark == null
                ? " at a place the YAML reader did not give"
                : " at line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1);
        return "A configuration file could not be read as YAML ("
                + cause.getClass().getSimpleName() + ")" + where + ". The text of that line is not shown.";
    }
}
