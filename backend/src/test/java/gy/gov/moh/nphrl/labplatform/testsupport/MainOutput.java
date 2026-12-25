package gy.gov.moh.nphrl.labplatform.testsupport;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.List;
import java.util.stream.Stream;

/**
 * The application's main output (the folder its classes are compiled to), for the architecture tests that must read ALL
 * of the application's code, whatever its package (code review of M2-U7, round 2, finding 1).
 *
 * <p>Why a folder and not a package: ArchUnit records the calls and references of the classes it imports, and only
 * resolves the others (their names and hierarchy, no code). An import by package leaves out a supertype of an imported
 * class that lives in another package, so that supertype's code is never read. The folder holds every class the
 * application compiles, in every package.
 *
 * <p>Which code is ours is decided by where a class was loaded from, not by its name: a class from a folder on the class
 * path (the main or the test output) is ours; a class from a jar, or from the JDK, is a library's.
 */
public final class MainOutput {

    private MainOutput() {}

    /** The main output folder: where the application's own class was loaded from. */
    public static Path path() {
        try {
            return Path.of(LabPlatformApplication.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
        } catch (URISyntaxException unusable) {
            throw new IllegalStateException("the main output's location", unusable);
        }
    }

    /**
     * Every class of the main output, imported with its code (calls and references), in every package. Imported once
     * per JVM and shared (ArchUnit's {@code JavaClasses} is immutable), so the tests that use it do not each pay for it.
     */
    public static JavaClasses importAll() {
        return Imported.ALL;
    }

    /** The holder idiom: the import happens on first use, once, thread-safely. */
    private static final class Imported {
        static final JavaClasses ALL = new ClassFileImporter().importPath(path());
    }

    /** The binary name of every class file of the main output ({@code module-info} and {@code package-info} left out). */
    public static List<String> classNames() {
        Path root = path();
        List<Path> classFiles;
        try (Stream<Path> files = Files.walk(root)) {
            classFiles =
                    files.filter(file -> file.toString().endsWith(".class")).toList();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        if (classFiles.size() <= 100) {
            throw new AssertionError("the main output holds only " + classFiles.size() + " class files: " + root);
        }
        return classFiles.stream()
                .map(file -> root.relativize(file).toString().replace('\\', '/'))
                .map(relative -> relative.substring(0, relative.length() - ".class".length())
                        .replace('/', '.'))
                .filter(name -> !name.endsWith("module-info") && !name.endsWith("package-info"))
                .sorted()
                .toList();
    }

    /** The class of that binary name, loaded without initialising it; a class that cannot be loaded fails the test. */
    public static Class<?> load(String name) {
        try {
            return Class.forName(name, false, MainOutput.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError unloadable) {
            throw new AssertionError("a class cannot be loaded: " + name, unloadable);
        }
    }

    /**
     * Whether the class is the application's own code (main or test output): loaded from a folder, not from a jar or the
     * JDK. A class that cannot be loaded counts as ours, so that a check built on this fails rather than skips it.
     */
    public static boolean isOwnCode(String name) {
        Class<?> type;
        try {
            type = Class.forName(name, false, MainOutput.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError unloadable) {
            return true;
        }
        CodeSource source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            return false; // the JDK
        }
        try {
            return Files.isDirectory(Path.of(source.getLocation().toURI()));
        } catch (URISyntaxException | IllegalArgumentException unusable) {
            return false;
        }
    }
}
