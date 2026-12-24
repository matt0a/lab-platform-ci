package gy.gov.moh.nphrl.labplatformtest.privacy.registered.internal;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * A home-made mapping annotation for {@code PrivacyArchitectureTest} (code review round 3 of unit M4-C2, suggestion 6,
 * the case the evidence called U3): it carries {@code @RequestMapping} (the shortcuts such as {@code @GetMapping} may sit
 * on methods only), so Spring registers a method that carries it, as it does {@code @GetMapping} itself.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@RequestMapping(method = RequestMethod.GET, path = "/planted/meta")
public @interface FigureGet {}
