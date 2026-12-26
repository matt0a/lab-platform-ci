package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * The whole application starts without {@code labplatform.files.root} (plan M2.13, acceptance), as every deployment
 * does until a consumer needs file storage: there is no {@link ObjectStore} bean. Same context configuration as
 * {@code LabPlatformApplicationTests}, so the context is reused. The start with the setting is
 * {@link FilesRootStartupIT}'s.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FilesStartupIT {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private FilesProperties properties;

    @Test
    void theApplicationStartsWithNoObjectStoreWhenNoRootIsSet() {
        assertThat(properties.root())
                .as("application.yaml and application-test.yaml set no root")
                .isNull();
        assertThat(context.getBeanNamesForType(ObjectStore.class)).isEmpty();
        assertThat(context.getBeanNamesForType(FilesystemObjectStore.class)).isEmpty();
    }
}
