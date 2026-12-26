package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@link AuditedEvent} is exactly the bare type Amendment 27 (K3) defines for A27-U0: three methods, {@code actorId()}
 * abstract, {@code systemAllowed()} false and {@code source()} null by default. Its enforcement on events is stage 4's
 * ({@code AuditLog} and {@code AuditActorRuleTest}, M4.5).
 */
class AuditedEventTest {

    /** A test-only event with an actor, as an implementing record is written. */
    record ActorEvent(UUID actorId) implements AuditedEvent {}

    /** A test-only event of the system, overriding the two defaults as explicit methods. */
    record SystemEvent(UUID eventId) implements AuditedEvent {
        @Override
        public UUID actorId() {
            return null;
        }

        @Override
        public boolean systemAllowed() {
            return true;
        }

        @Override
        public String source() {
            return "retention";
        }
    }

    @Test
    void theInterfaceHasExactlyItsThreeMethods() {
        assertThat(AuditedEvent.class.isInterface()).isTrue();
        // Synthetic methods left out: the coverage agent adds one ($jacocoInit) to an interface with default methods.
        assertThat(Arrays.stream(AuditedEvent.class.getDeclaredMethods())
                        .filter(method -> !method.isSynthetic())
                        .map(Method::getName))
                .containsExactlyInAnyOrder("actorId", "systemAllowed", "source");
    }

    @Test
    void actorIdIsAbstractAndTheOtherTwoAreDefaults() throws NoSuchMethodException {
        Method actorId = AuditedEvent.class.getDeclaredMethod("actorId");
        assertThat(actorId.getReturnType()).isEqualTo(UUID.class);
        assertThat(Modifier.isAbstract(actorId.getModifiers())).isTrue();

        Method systemAllowed = AuditedEvent.class.getDeclaredMethod("systemAllowed");
        assertThat(systemAllowed.getReturnType()).isEqualTo(boolean.class);
        assertThat(systemAllowed.isDefault()).isTrue();

        Method source = AuditedEvent.class.getDeclaredMethod("source");
        assertThat(source.getReturnType()).isEqualTo(String.class);
        assertThat(source.isDefault()).isTrue();
    }

    @Test
    void anEventWithAnActorIsNotASystemEventAndHasNoSource() {
        UUID actor = UUID.fromString("00000000-0000-7000-8000-000000000001");
        AuditedEvent event = new ActorEvent(actor);

        assertThat(event.actorId()).isEqualTo(actor);
        assertThat(event.systemAllowed()).isFalse();
        assertThat(event.source()).isNull();
    }

    @Test
    void anEventOfTheSystemOverridesTheDefaultsAsExplicitMethods() {
        AuditedEvent event = new SystemEvent(UUID.fromString("00000000-0000-7000-8000-000000000002"));

        assertThat(event.actorId()).isNull();
        assertThat(event.systemAllowed()).isTrue();
        assertThat(event.source()).isEqualTo("retention");
    }
}
