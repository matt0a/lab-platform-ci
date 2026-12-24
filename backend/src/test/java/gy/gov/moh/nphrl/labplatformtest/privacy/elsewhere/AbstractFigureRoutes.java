package gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere;

import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted interface of {@code PrivacyArchitectureTest} (code review round 3 of unit M4-C2, suggestion 6, the case the
 * evidence called U1): a mapping on an ABSTRACT interface method, in a package the test does not list. A controller that
 * implements it without any annotation of its own still has the method registered by Spring. Never implemented outside
 * the planted classes.
 */
public interface AbstractFigureRoutes<T> {

    @GetMapping("/planted/abstract")
    T abstractFigure();
}
