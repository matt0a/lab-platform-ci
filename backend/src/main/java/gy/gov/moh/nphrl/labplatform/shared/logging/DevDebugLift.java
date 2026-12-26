package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.util.function.Predicate;

/**
 * The developer's lift of the library level floor (plan M2.6f, Amendment 14, D191): the name of the marker class that
 * shows a build with the TEST classes, and the look-up of that class, so that {@link LibraryLevelFloor} and
 * {@link RedactingAppender} decide alike.
 *
 * <p>The lift is not a setting of the application. It is asked for only by the second logging configuration
 * {@code logback-dev-debug.xml} ({@code <lifted>true</lifted>} on the floor and on the redacting appender), which exists
 * only among the test resources, and it is granted only where {@value #MARKER_CLASS}, a class of the test sources, is
 * visible through the component's own class loader. The jar that is built and deployed holds neither, so the packaged
 * application cannot lift the floor. What the look-up shows, and what it does not (it does not authenticate a test
 * build; whoever controls the launch can add a class of that name), is said in Amendment 14's "What this does not
 * prove".
 *
 * <p>Plain class with no Spring dependency: logback creates the components that use it before any application context
 * exists.
 */
final class DevDebugLift {

    /** The marker class, held by name: it is in the test sources and is never referenced as a type here. */
    static final String MARKER_CLASS = "gy.gov.moh.nphrl.labplatform.shared.logging.DevDebugMarker";

    /** The status WARN of a component that lifts: Spring Boot prints it on standard error at each initialisation. */
    static final String LIFTED = "Library debug logging is ON (development build only).";

    /**
     * The status ERROR of a component asked to lift where the marker is not visible. It stays at INFO; Spring Boot
     * treats an ERROR in logback's status during its configuration as a configuration error and stops the start.
     */
    static final String NO_LIFT_IN_THIS_BUILD = "A lift of the library level floor was asked for, and this build has"
            + " none (no development marker on the class path); library lines stay at INFO.";

    /** The real look-up: the marker class is visible through {@code loader}, without being initialised. */
    static final Predicate<ClassLoader> MARKER_VISIBLE = DevDebugLift::markerVisible;

    private DevDebugLift() {}

    /** True if {@value #MARKER_CLASS} can be loaded through {@code loader} (null: the system class loader). */
    static boolean markerVisible(ClassLoader loader) {
        try {
            Class.forName(MARKER_CLASS, false, loader == null ? ClassLoader.getSystemClassLoader() : loader);
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    /**
     * The decision of a component when it starts: lifted only if asked and the marker is visible through
     * {@code loader}. A look-up that throws counts as not found.
     */
    static boolean granted(boolean asked, Predicate<ClassLoader> lookup, ClassLoader loader) {
        if (!asked) {
            return false;
        }
        try {
            return lookup.test(loader);
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
