package gy.gov.moh.nphrl.labplatform.shared;

import org.springframework.core.Ordered;

/**
 * The orders of the application's failure analyzers (plan M2.6w, Amendment 26). Spring Boot's {@code FailureAnalyzers}
 * sorts every analyzer with {@code AnnotationAwareOrderComparator} and takes the first that answers. Its own analyzers
 * carry no order ({@link Ordered#LOWEST_PRECEDENCE}), except two of order 0 that answer a missing web server factory and
 * a missing bean, never a binding failure. So the application's specific analyzers come first, then the analyzers of a
 * refused setting, then Spring Boot's unordered ones ({@code BindFailureAnalyzer} among them), whatever the class-path
 * order of the {@code spring.factories} files.
 *
 * <p>In the module's own package, not in {@code shared.internal}, because the specific analyzers live in other modules
 * ({@code identity}, {@code config}, {@code jobs}), which may use only this package of {@code shared}.
 */
public final class FailureAnalyzerOrder {

    /** The application's analyzers of one specific failure: ahead of the refused-setting analyzers. */
    public static final int SPECIFIC = Ordered.LOWEST_PRECEDENCE - 2;

    /** The analyzers of a refused setting: ahead of Spring Boot's unordered ones. */
    public static final int REFUSED_SETTING = Ordered.LOWEST_PRECEDENCE - 1;

    private FailureAnalyzerOrder() {}
}
