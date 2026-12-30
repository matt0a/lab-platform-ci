package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import gy.gov.moh.nphrl.labplatform.accessioning.internal.Priority;
import gy.gov.moh.nphrl.labplatform.accessioning.internal.Sample;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** The stamp at insert, without a database (main-application plan, section 5d, step M4.32), on {@link Sample}. */
class InstallationProvenanceListenerTest {

    private static final Instant NOW = Instant.parse("2026-11-16T13:30:00Z");

    @Test
    void anUnstatedRecordTakesTheInstallationsValue() {
        Sample real = sample();
        listener("real").stamp(real);
        assertThat(real.provenance()).isSameAs(Provenance.REAL);
        assertThat(real.isSynthetic()).isFalse();

        Sample synthetic = sample();
        listener("synthetic").stamp(synthetic);
        assertThat(synthetic.provenance()).isSameAs(Provenance.SYNTHETIC);
        assertThat(synthetic.isSynthetic()).isTrue();
    }

    @Test
    void aStatedRecordIsLeftAsItIs() {
        Sample stated = sample();
        stated.stampProvenance(Provenance.REAL);

        listener("synthetic").stamp(stated);

        assertThat(stated.provenance()).isSameAs(Provenance.REAL);
    }

    @Test
    void aRecordIsStampedOnceAndNeverWithNothing() {
        Sample sample = sample();
        assertThatNullPointerException().isThrownBy(() -> sample.stampProvenance(null));
        assertThat(sample.provenanceStated()).isFalse();

        sample.stampProvenance(Provenance.REAL);

        assertThat(sample.provenanceStated()).isTrue();
        assertThatIllegalStateException().isThrownBy(() -> sample.stampProvenance(Provenance.SYNTHETIC));
        assertThat(sample.provenance()).isSameAs(Provenance.REAL);
    }

    @Test
    void bothReadersRefuseBeforeTheStamp() {
        Sample sample = sample();

        assertThatIllegalStateException()
                .isThrownBy(sample::provenance)
                .withMessage("The sample's synthetic flag is not stated yet.");
        assertThatIllegalStateException()
                .isThrownBy(sample::isSynthetic)
                .withMessage("The sample's synthetic flag is not stated yet.");
    }

    private static InstallationProvenanceListener listener(String installation) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        environment.setProperty(InstallationData.SETTING, installation);
        return new InstallationProvenanceListener(new InstallationData(environment));
    }

    private static Sample sample() {
        return new Sample("NPHRL-261116-0042", UUID.randomUUID(), UUID.randomUUID(), null, NOW, Priority.ROUTINE, NOW);
    }
}
