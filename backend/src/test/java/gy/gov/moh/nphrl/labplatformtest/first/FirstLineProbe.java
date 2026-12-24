package gy.gov.moh.nphrl.labplatformtest.first;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import org.slf4j.LoggerFactory;

/**
 * A child JVM's main class for {@code FirstConfigurationIT} (main-application plan, Amendment 22, step M2.6l). Two
 * modes, by its first argument:
 *
 * <ul>
 *   <li>{@value #FIRST_LINE}: before anything else, it logs one ERROR with an exception whose message holds a plain
 *       marker and a patient code ({@link SyntheticMarkers#FIRST_LINE_VALUES}), on an invented library logger and on
 *       an application logger. So the first SLF4J use of the process is that line: logback's auto-configuration runs
 *       there, with the first configuration when its service descriptor is on the class path, and with logback's
 *       {@code BasicConfigurator} when it is not (the control).
 *   <li>{@value #BOUNDARY} (a demonstration of change (g)'s unsupported arrangement, run on the class path WITHOUT the
 *       descriptor): logback initialises first, in this loader; then a child-first loader of its own, over the main
 *       output given as the second argument, defines the application's classes with the descriptor beside them; then
 *       the ERROR is logged. Logback never sees a descriptor that only a child loader holds (fact 1), so
 *       {@code BasicConfigurator} prints it, marker and all.
 * </ul>
 *
 * It catches nothing it does not expect and prints nothing of its own but the registry's fixed confirmations.
 */
@MarkerBoundary
public final class FirstLineProbe {

    public static final String FIRST_LINE = "first-line";

    public static final String BOUNDARY = "boundary";

    /** Plan M2.6u (Amendment 25): logs a look-alike patient code as the whole message, before anything else. */
    public static final String LOOK_ALIKE = "look-alike";

    /** An invented library logger, and an application logger. */
    public static final String LIBRARY = "com.example.invented.library.FirstLine";

    public static final String APPLICATION = "gy.gov.moh.nphrl.labplatform.invented.FirstLine";

    /** The event's own message on each logger: fixed words, no value. */
    public static final String LIBRARY_MESSAGE = "first line from a library";

    public static final String APPLICATION_MESSAGE = "first line from the application";

    public static final String BOUNDARY_MESSAGE = "a line across the loader boundary";

    /** The class and the service descriptor the child loader must hold. */
    static final String CONFIGURATOR = "gy.gov.moh.nphrl.labplatform.shared.logging.FirstLoggingConfigurator";

    static final String DESCRIPTOR = "META-INF/services/ch.qos.logback.classic.spi.Configurator";

    private FirstLineProbe() {}

    public static void main(String[] arguments) throws IOException, ClassNotFoundException {
        if (arguments.length == 1 && FIRST_LINE.equals(arguments[0])) {
            LoggerFactory.getLogger(LIBRARY)
                    .error(
                            LIBRARY_MESSAGE,
                            MarkerAssertions.exception(
                                    IllegalStateException.class, SyntheticMarkers.FIRST_LINE_VALUES));
            LoggerFactory.getLogger(APPLICATION)
                    .error(
                            APPLICATION_MESSAGE,
                            MarkerAssertions.exception(
                                    IllegalStateException.class, SyntheticMarkers.FIRST_LINE_VALUES));
            System.out.println(SyntheticMarkers.FIRST_LINE_DONE.boundaryText());
        } else if (arguments.length == 2 && BOUNDARY.equals(arguments[0])) {
            LoggerFactory.getILoggerFactory();
            URL mainOutput = Path.of(arguments[1]).toUri().toURL();
            try (ChildFirst child = new ChildFirst(mainOutput, FirstLineProbe.class.getClassLoader())) {
                Class<?> configurator = child.loadClass(CONFIGURATOR);
                URL descriptor = child.getResource(DESCRIPTOR);
                if (configurator.getClassLoader() == child
                        && descriptor != null
                        && descriptor.toString().startsWith(mainOutput.toString())) {
                    System.out.println(SyntheticMarkers.BOUNDARY_LOADED.boundaryText());
                }
            }
            LoggerFactory.getLogger(APPLICATION)
                    .error(
                            BOUNDARY_MESSAGE,
                            MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.BOUNDARY_VALUES));
        } else if (arguments.length == 1 && LOOK_ALIKE.equals(arguments[0])) {
            LoggerFactory.getLogger(APPLICATION)
                    .error(SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE.boundaryText());
        } else {
            throw new IllegalArgumentException(
                    "arguments: " + FIRST_LINE + " | " + BOUNDARY + " <main output> | " + LOOK_ALIKE);
        }
    }

    /**
     * A child-first loader over one folder: the application's own classes and resources come from that folder first
     * (the parent's class path holds a copy of them too, without the descriptor); everything else from the parent.
     */
    static final class ChildFirst extends URLClassLoader {

        private static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform.";

        ChildFirst(URL folder, ClassLoader parent) {
            super(new URL[] {folder}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && name.startsWith(APPLICATION_PACKAGE)) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException notHere) {
                        loaded = null;
                    }
                }
                if (loaded == null) {
                    return super.loadClass(name, resolve);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }
    }
}
