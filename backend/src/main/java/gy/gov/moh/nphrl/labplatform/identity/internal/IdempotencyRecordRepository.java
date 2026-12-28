package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Idempotency records through JPA (department-filtered): only loading a claimed record to complete it. Lookups by key
 * and claims are SQL in {@link IdempotencyStore}. A plain {@link Repository}: no delete, no listing.
 */
interface IdempotencyRecordRepository extends Repository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findById(UUID id);

    IdempotencyRecord saveAndFlush(IdempotencyRecord record);
}
