package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.SpringAsmInfo;
import org.springframework.asm.Type;
import org.springframework.boot.SpringApplication;

/**
 * The order of {@link LabPlatformApplication#main}'s statements (main-application plan, Amendment 22, change (h), step
 * M2.6i), read from the class file with Spring's ASM, without running {@code main}: the locale first (logback's date
 * converter takes it when the first configuration's encoder starts), then the first logging configuration, then the
 * handler of uncaught exceptions, then the start. And {@code initialiseLoggingFirst} is what initialises SLF4J: it asks
 * for SLF4J's logger factory and does nothing else.
 *
 * <p>The calls are read in byte-code order. {@code main} has no branch, so that is the order in which they run.
 */
class LabPlatformApplicationMainOrderTest {

    private static final String APPLICATION = Type.getInternalName(LabPlatformApplication.class);

    @Test
    void mainsFirstFourCallsAreTheLocaleTheFirstLoggingConfigurationTheHandlerAndTheStart() throws IOException {
        List<String> calls = callsOf(LabPlatformApplication.class, "main", "([Ljava/lang/String;)V");

        assertThat(calls).as("main's method calls").isNotNull().hasSizeGreaterThanOrEqualTo(4);
        assertThat(calls.subList(0, 4))
                .as("main's first four method calls, in order")
                .containsExactly(
                        APPLICATION + ".useEnglishUnlessAlready",
                        APPLICATION + ".initialiseLoggingFirst",
                        APPLICATION + ".installUncaughtExceptionHandler",
                        Type.getInternalName(SpringApplication.class) + ".run");
    }

    @Test
    void initialiseLoggingFirstAsksSlf4jForItsLoggerFactoryAndNothingElse() throws IOException {
        List<String> calls = callsOf(LabPlatformApplication.class, "initialiseLoggingFirst", "()V");

        assertThat(calls)
                .as("initialiseLoggingFirst's method calls")
                .isNotNull()
                .containsExactly(Type.getInternalName(LoggerFactory.class) + ".getILoggerFactory");
    }

    /** Not vacuous: the reader finds a method's calls, and answers null for a method that is not there. */
    @Test
    void theReaderFindsCallsAndTellsAMissingMethodApart() throws IOException {
        assertThat(callsOf(LabPlatformApplication.class, "installUncaughtExceptionHandler", "()V"))
                .contains("java/lang/Thread.setDefaultUncaughtExceptionHandler");
        assertThat(callsOf(LabPlatformApplication.class, "noSuchMethod", "()V")).isNull();
    }

    /**
     * The method calls of one method of {@code type}, in byte-code order, each as its owner's internal name, a dot and
     * the method's name; null if the class has no method of that name and descriptor.
     */
    static List<String> callsOf(Class<?> type, String name, String descriptor) throws IOException {
        String resource = type.getSimpleName() + ".class";
        byte[] bytes;
        try (InputStream in = type.getResourceAsStream(resource)) {
            assertThat(in).as("the class file " + resource).isNotNull();
            bytes = in.readAllBytes();
        }
        List<String> calls = new ArrayList<>();
        boolean[] found = new boolean[1];
        new ClassReader(bytes)
                .accept(
                        new ClassVisitor(SpringAsmInfo.ASM_VERSION) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String method, String desc, String signature, String[] exceptions) {
                                if (!method.equals(name) || !desc.equals(descriptor)) {
                                    return null;
                                }
                                found[0] = true;
                                return new MethodVisitor(SpringAsmInfo.ASM_VERSION) {
                                    @Override
                                    public void visitMethodInsn(
                                            int opcode, String owner, String called, String calledDesc, boolean itf) {
                                        calls.add(owner + "." + called);
                                    }
                                };
                            }
                        },
                        ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0] ? calls : null;
    }
}
