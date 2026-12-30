package gy.gov.moh.nphrl.labplatform.alerts.internal;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Alerts, read only. Department-scoped by the Hibernate department filter. */
public interface AlertEventRepository extends JpaRepository<AlertEvent, UUID> {}
