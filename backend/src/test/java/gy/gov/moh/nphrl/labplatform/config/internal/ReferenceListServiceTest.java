package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unit M6-U3's code review round 1, finding 9: each reference list answer is read in one read-only
 * {@code REPEATABLE READ} snapshot, so its release number, {@code confirmed} and rows belong to one committed release
 * (step M6.9). The property rests on the annotation, so the annotation is pinned on both public methods, read as Spring
 * reads it.
 */
class ReferenceListServiceTest {

    @ParameterizedTest
    @ValueSource(strings = {"organisms", "cards"})
    void eachListIsReadInOneReadOnlyRepeatableReadTransaction(String name) throws NoSuchMethodException {
        Method method = ReferenceListService.class.getMethod(name);

        Transactional transactional = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);

        assertThat(transactional).as(name).isNotNull();
        assertThat(transactional.readOnly()).as(name).isTrue();
        assertThat(transactional.isolation()).as(name).isEqualTo(Isolation.REPEATABLE_READ);
    }
}
