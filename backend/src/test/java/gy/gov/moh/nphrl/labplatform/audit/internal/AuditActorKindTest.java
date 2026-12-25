package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventResponse.Actor;
import gy.gov.moh.nphrl.labplatform.audit.internal.AuditEventResponse.ActorKind;
import org.junit.jupiter.api.Test;

/**
 * The audit row's three actor kinds (main-application plan M3.7a, erratum F3), without a Spring context: no user is
 * {@code SYSTEM}; a user whose login is withheld is {@code WITHHELD}, never {@code SYSTEM}, and carries no login; a
 * named user is {@code USER} with the login.
 */
class AuditActorKindTest {

    @Test
    void aRowWithoutAUserIsSystem() {
        assertThat(AuditEventResponse.actorOf(false, null)).isEqualTo(new Actor(null, ActorKind.SYSTEM));
    }

    @Test
    void aUserWhoseLoginIsWithheldIsWithheldNeverSystemAndNamesNoOne() {
        assertThat(AuditEventResponse.actorOf(true, null)).isEqualTo(new Actor(null, ActorKind.WITHHELD));
    }

    @Test
    void aNamedUserIsUserWithTheLogin() {
        assertThat(AuditEventResponse.actorOf(true, "haemchem.entry"))
                .isEqualTo(new Actor("haemchem.entry", ActorKind.USER));
    }
}
