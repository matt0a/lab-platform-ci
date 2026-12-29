package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.internal.RegisteredJobHandlers;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * The job handlers of the running application against the reviewed lists of {@link DataAccessArchitectureTest}
 * (main-application plan M2.9, Amendment 11, Change 4), in the shared isolation context:
 *
 * <ul>
 *   <li>the permission set the job runner copied for each kind at startup ({@code JobRunner.registeredPermissions()})
 *       equals {@link DataAccessArchitectureTest#JOB_HANDLER_PERMISSIONS} exactly, so a handler that widens its
 *       {@code taskPermissions()}, or a kind nobody reviewed, fails here;
 *   <li>the handler beans are exactly the allow-listed classes, and each one's {@code payloadType()} is the record its
 *       class declares, whose components pass the payload rule
 *       ({@link DataAccessArchitectureTest#payloadTypeProblems}).
 * </ul>
 */
class JobHandlersIT extends DepartmentIsolationIT {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private List<JobHandler<?>> handlers;

    @Test
    void theRunnerHoldsExactlyTheExpectedPermissionSetOfEachKind() {
        assertThat(RegisteredJobHandlers.permissions(context))
                .as("JobRunner.registeredPermissions()")
                .isEqualTo(DataAccessArchitectureTest.JOB_HANDLER_PERMISSIONS);
    }

    @Test
    void theHandlerBeansAreTheAllowListedClassesAndReadTheReviewedPayloads() {
        Set<String> beanClasses = handlers.stream()
                .map(handler -> AopUtils.getTargetClass(handler).getName())
                .collect(Collectors.toSet());
        assertThat(beanClasses).isEqualTo(DataAccessArchitectureTest.JOB_HANDLER_ALLOW_LIST);

        for (JobHandler<?> handler : handlers) {
            Class<?> handlerClass = AopUtils.getTargetClass(handler);
            Class<?> payload = handler.payloadType();
            assertThat(payload)
                    .as("%s reads the payload its class declares", handlerClass.getSimpleName())
                    .isEqualTo(DataAccessArchitectureTest.payloadTypeOf(handlerClass));
            Map<String, String> texts =
                    DataAccessArchitectureTest.JOB_PAYLOAD_TEXTS.getOrDefault(payload.getName(), Map.of());
            assertThat(DataAccessArchitectureTest.payloadTypeProblems(payload, texts))
                    .as("the payload of %s", handlerClass.getSimpleName())
                    .isEmpty();
            assertThat(handler.taskPermissions())
                    .as("%s declares the reviewed set", handlerClass.getSimpleName())
                    .isEqualTo(DataAccessArchitectureTest.JOB_HANDLER_PERMISSIONS.get(handler.kind()));
        }
    }
}
