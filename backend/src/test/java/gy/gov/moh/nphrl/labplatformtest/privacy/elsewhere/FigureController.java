package gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere;

import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted base of {@code PrivacyArchitectureTest} before round 3 on unit M4-C2 (the fresh reading, finding 2 (b)): an
 * abstract controller in a package the test does not list, whose mapped method answers the subclass's type argument.
 * Outside the main package, so no context scans it. Never instantiated.
 */
public abstract class FigureController<T> {

    @GetMapping("/planted/figure")
    public T figure() {
        return null;
    }
}
