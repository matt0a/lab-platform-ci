package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The test helper {@link ObjectGraph} (plan M2.6a, correction 2): it finds what it must, and fails on what it cannot. */
class ObjectGraphTest {

    /** The object the walks look for. */
    static final class Secret {}

    static class Parent {
        private final Object hidden;

        Parent(Object hidden) {
            this.hidden = hidden;
        }

        @Override
        public String toString() {
            return "parent of " + hidden.getClass().getSimpleName();
        }
    }

    static final class Child extends Parent {
        Child(Object hidden) {
            super(hidden);
        }
    }

    static final class Holder {
        private final Object held;

        Holder(Object held) {
            this.held = held;
        }
    }

    @Test
    void findsAnObjectInAPrivateInheritedField() {
        Secret secret = new Secret();

        assertThat(ObjectGraph.reachableFrom(new Child(secret))).containsOnlyOnce(secret);
    }

    @Test
    void findsAnObjectInsideAnArrayInsideAnArrayList() {
        Secret secret = new Secret();
        List<Object> list = new ArrayList<>(List.of("a", new Object[] {1, secret}));

        assertThat(ObjectGraph.reachableFrom(new Holder(list))).containsOnlyOnce(secret);
    }

    @Test
    void findsAnObjectAsAMapValueAndAsAMapKey() {
        Secret value = new Secret();
        Secret key = new Secret();
        Map<Object, Object> map = new HashMap<>();
        map.put("k", value);
        map.put(key, "v");

        assertThat(ObjectGraph.reachableFrom(new Holder(map))).contains(value, key);
    }

    @Test
    void findsAnObjectInAnAtomicReferenceAndInAnOptional() {
        Secret inReference = new Secret();
        Secret inOptional = new Secret();

        assertThat(ObjectGraph.reachableFrom(new Holder(new AtomicReference<>(inReference))))
                .containsOnlyOnce(inReference);
        assertThat(ObjectGraph.reachableFrom(new Holder(Optional.of(inOptional))))
                .containsOnlyOnce(inOptional);
    }

    @Test
    void statedLeavesAreAccepted() {
        Object[] leaves = {
            "s",
            1,
            2L,
            'c',
            true,
            1.5d,
            TimeUnit.SECONDS,
            String.class,
            Thread.currentThread(),
            Instant.EPOCH,
            UUID.randomUUID(),
            new StackTraceElement("example.Type", "method", "Type.java", 1)
        };

        assertThat(ObjectGraph.reachableFrom(new Holder(leaves))).contains(leaves);
    }

    @Test
    void anUnknownJdkObjectFailsTheWalk() {
        assertThatThrownBy(() -> ObjectGraph.reachableFrom(new Holder(new BitSet())))
                .isInstanceOf(ObjectGraph.UnknownJdkObject.class)
                .hasMessageContaining("java.util.BitSet");
    }

    @Test
    void aCycleEnds() {
        List<Object> list = new ArrayList<>();
        list.add(list);

        assertThat(ObjectGraph.reachableFrom(new Holder(list))).contains(list);
    }
}
