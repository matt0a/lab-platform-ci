package gy.gov.moh.nphrl.labplatformtest.observer;

import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;

/**
 * The source of the small Spring Boot context of {@code StatementObserverTest}'s JPA case (main-application plan
 * M4.2c): only the data source and Hibernate, mapping only {@link ObserverProbeRecord}. Not a component; outside the
 * application's package, like the entity.
 */
@ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
@EntityScan(basePackageClasses = ObserverProbeRecord.class)
public class ObserverJpaProbe {}
