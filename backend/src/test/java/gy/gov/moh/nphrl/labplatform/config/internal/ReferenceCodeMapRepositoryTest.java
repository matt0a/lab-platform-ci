package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;

/**
 * The code-map rows' store offers only what the loader and the reader need (stage 6, M6.8; the pattern of
 * {@code ReferenceReleaseRepositoryTest}): the bare {@link Repository} with an insert and three finders, so no
 * {@code delete*}, {@code deleteAll}, {@code saveAll} or {@code flush} could remove or rewrite a release's set. A member
 * added later turns this red, and the change is then reviewed.
 */
class ReferenceCodeMapRepositoryTest {

    @Test
    void theRepositoryExtendsOnlyTheBareRepositoryOfMapsById() {
        assertThat(ReferenceCodeMapRepository.class.getInterfaces()).containsExactly(Repository.class);
        assertThat(ReferenceCodeMapRepository.class.getGenericInterfaces()[0].getTypeName())
                .isEqualTo(Repository.class.getName() + "<" + ReferenceCodeMap.class.getName() + ", "
                        + UUID.class.getName() + ">");
    }

    @Test
    void theRepositoryDeclaresExactlyAnInsertAndItsFinders() {
        assertThat(Arrays.stream(ReferenceCodeMapRepository.class.getDeclaredMethods())
                        .map(Method::getName)
                        .sorted())
                .containsExactly(
                        "findByReleaseId",
                        "findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn",
                        "findByReleaseIdAndCodeKindAndCodeSystemAndPlatformCodeAndDirectionIn",
                        "save");
        assertThat(Arrays.stream(ReferenceCodeMapRepository.class.getMethods())
                        .map(Method::getName)
                        .filter(name ->
                                name.startsWith("delete") || name.equals("saveAll") || name.startsWith("flush")))
                .as("no delete, saveAll or flush is reachable through the store")
                .isEmpty();
    }
}
