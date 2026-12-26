package gy.gov.moh.nphrl.labplatformtest.dump;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The child JVM's main class for {@code HibernateEntityDumpIT} (plan M2.6f; case A of Amendment 14, correction 2): a
 * Spring Boot start with only the data source and Hibernate (no application beans, no configuration files; the data
 * source and the levels come as arguments), which saves and flushes one {@link DumpProbeRecord} whose note is the
 * synthetic marker {@link SyntheticMarkers#DUMP_ENTITY_NOTE}, then prints {@link SyntheticMarkers#DUMP_PROBE_DONE}.
 * All arguments go to Spring Boot.
 *
 * <p>The note is a registry constant written here, not an argument: an argument is part of the system property
 * {@code sun.java.command}, which Hibernate's {@code org.hibernate.orm.factory} prints at DEBUG with every system
 * property (HHH90020001). As an argument the marker would stand in that line however the entity's state is treated
 * (M2.6f gate 2), and the tests could not tell the two apart. Case A puts two OTHER markers on the command line on
 * purpose, to test that very line.
 */
@MarkerBoundary
@ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
@EntityScan(basePackageClasses = DumpProbeRecord.class)
public class HibernateEntityDumpProbe {

    public static void main(String[] springArguments) {
        SpringApplication application = new SpringApplication(HibernateEntityDumpProbe.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext context = application.run(springArguments)) {
            EntityManagerFactory factory = context.getBean(EntityManagerFactory.class);
            EntityManager entityManager = factory.createEntityManager();
            try {
                entityManager.getTransaction().begin();
                entityManager.persist(
                        new DumpProbeRecord(UUID.randomUUID(), SyntheticMarkers.DUMP_ENTITY_NOTE.boundaryText()));
                entityManager.flush();
                entityManager.getTransaction().commit();
            } finally {
                entityManager.close();
            }
        }
        System.out.println(SyntheticMarkers.DUMP_PROBE_DONE.boundaryText());
    }
}
