package gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere;

import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted interface of {@code PrivacyArchitectureTest} before round 3 on unit M4-C2 (the fresh reading, finding 2 (b)):
 * a mapped default method in a package the test does not list, answering the implementer's type argument. Never
 * implemented outside the planted classes.
 */
public interface FigureRoutes<T> {

    @GetMapping("/planted/fallback")
    default T fallback() {
        return null;
    }
}
