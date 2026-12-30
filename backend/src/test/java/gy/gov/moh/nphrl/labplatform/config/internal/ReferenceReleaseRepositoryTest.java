package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;

/**
 * The store of reference releases offers only what the loader needs (unit M6-U1a's privacy review, note 5): the
 * repository extends Spring Data's bare {@link Repository} and declares exactly {@code save},
 * {@code findByKindOrderByReleaseAsc} and, since unit M6-U2b's review round 1 (finding 4), the readers' id-only
 * {@code findFirstByKindOrderByReleaseDesc} and, since step M6.8a, {@code findById} (for {@code ReferenceData.release})
 * and, since M6.8, the id-only {@code findByKindAndRelease} (the code maps' counts), so it has no {@code delete*},
 * {@code deleteAll} or {@code saveAll} that could remove or rewrite class B history where one account owns
 * everything. A member added later turns this red, and the change is then reviewed. Every later class B store of
 * stage 6 and 7 follows the same pattern.
 */
class ReferenceReleaseRepositoryTest {

    @Test
    void theRepositoryExtendsOnlyTheBareRepositoryOfReleasesById() {
        assertThat(ReferenceReleaseRepository.class.getInterfaces()).containsExactly(Repository.class);
        assertThat(ReferenceReleaseRepository.class.getGenericInterfaces()[0].getTypeName())
                .isEqualTo(Repository.class.getName() + "<" + ReferenceRelease.class.getName() + ", "
                        + UUID.class.getName() + ">");
    }

    @Test
    void theRepositoryDeclaresExactlyAnInsertAndItsFinder() {
        assertThat(Arrays.stream(ReferenceReleaseRepository.class.getDeclaredMethods())
                        .map(Method::getName)
                        .sorted())
                .containsExactly(
                        "findById",
                        "findByKindAndRelease",
                        "findByKindOrderByReleaseAsc",
                        "findFirstByKindOrderByReleaseDesc",
                        "save");
        assertThat(Arrays.stream(ReferenceReleaseRepository.class.getMethods())
                        .map(Method::getName)
                        .filter(name ->
                                name.startsWith("delete") || name.equals("saveAll") || name.startsWith("flush")))
                .as("no delete, saveAll or flush is reachable through the store")
                .isEmpty();
    }
}
