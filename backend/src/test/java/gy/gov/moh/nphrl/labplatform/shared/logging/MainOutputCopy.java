package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * A copy of the main output folder ({@code target/classes}) WITHOUT the first configuration's service descriptor and
 * with everything else identical: the registry, the main classes, the failure analyzers and the resources stay (step
 * M2.6l). A child JVM given this copy in place of the main output (through
 * {@link ChildJvm#classPathWithMainOutput}) differs from the protected one only in service discovery, so it is the
 * control of each absence {@code FirstConfigurationIT} shows.
 */
final class MainOutputCopy {

    /** The first configuration's service descriptor, relative to the main output. */
    static final String DESCRIPTOR = "META-INF/services/ch.qos.logback.classic.spi.Configurator";

    private MainOutputCopy() {}

    /** This JVM's main output folder: the one {@code target/classes} entry of its class path. */
    static Path mainOutput() {
        List<String> mains = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(ChildJvm::isMainOutput)
                .toList();
        assertThat(mains).as("the main output folder on this JVM's class path").hasSize(1);
        return Path.of(mains.getFirst());
    }

    /**
     * Copies the main output into {@code target} (a new folder, not named {@code classes}), leaving out
     * {@value #DESCRIPTOR} only; asserts that the source held it, that the copy does not, and that every other file was
     * copied.
     */
    static Path withoutDescriptor(Path target) throws IOException {
        Path source = mainOutput();
        assertThat(source.resolve(DESCRIPTOR))
                .as("the main output holds the first configuration's service descriptor")
                .isRegularFile();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(source)) {
            files = walk.filter(Files::isRegularFile).toList();
        }
        int copied = 0;
        for (Path file : files) {
            Path relative = source.relativize(file);
            if (relative.toString().replace('\\', '/').equals(DESCRIPTOR)) {
                continue;
            }
            Path destination = target.resolve(relative.toString());
            Files.createDirectories(destination.getParent());
            Files.copy(file, destination);
            copied++;
        }
        assertThat(target.resolve(DESCRIPTOR))
                .as("the copy holds no service descriptor")
                .doesNotExist();
        assertThat(copied).as("every file but the descriptor copied").isEqualTo(files.size() - 1);
        return target;
    }

    /** The application's {@code spring.factories}, relative to the main output. */
    static final String FACTORIES = "META-INF/spring.factories";

    /**
     * Copies the main output into {@code target} with every file identical, the first configuration's descriptor
     * included, except {@value #FACTORIES}, from which each line naming one of {@code classNames} is left out (plan
     * M2.6w: the control of {@code RefusedSettingIT}, a start without the application's refused-setting analyzers).
     * Asserts that each name was in the source's file once and is in no line of the copy's.
     */
    static Path withoutFactoryLines(Path target, List<String> classNames) throws IOException {
        Path source = mainOutput();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(source)) {
            files = walk.filter(Files::isRegularFile).toList();
        }
        for (Path file : files) {
            Path relative = source.relativize(file);
            Path destination = target.resolve(relative.toString());
            Files.createDirectories(destination.getParent());
            if (!relative.toString().replace('\\', '/').equals(FACTORIES)) {
                Files.copy(file, destination);
                continue;
            }
            List<String> lines = Files.readAllLines(file, java.nio.charset.StandardCharsets.ISO_8859_1);
            for (String name : classNames) {
                assertThat(lines.stream().filter(line -> line.contains(name)))
                        .as("%s registered once in the main output", name)
                        .hasSize(1);
            }
            Files.write(
                    destination,
                    lines.stream()
                            .filter(line -> classNames.stream().noneMatch(line::contains))
                            .toList(),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        List<String> copied =
                Files.readAllLines(target.resolve(FACTORIES), java.nio.charset.StandardCharsets.ISO_8859_1);
        for (String name : classNames) {
            assertThat(copied).as("%s left out of the copy", name).noneMatch(line -> line.contains(name));
        }
        assertThat(target.resolve(DESCRIPTOR))
                .as("the copy keeps the first configuration's descriptor")
                .isRegularFile();
        return target;
    }
}
