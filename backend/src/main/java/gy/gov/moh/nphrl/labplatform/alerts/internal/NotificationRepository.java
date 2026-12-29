package gy.gov.moh.nphrl.labplatform.alerts.internal;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

/**
 * Notifications. Department-scoped by the Hibernate department filter; every query also names the recipient and the
 * departments in which the caller holds {@code ALERT_READ}.
 */
public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    /** A recipient's notifications in the given departments (every state). */
    Page<Notification> findByRecipientUserIdAndDepartmentIdIn(
            UUID recipientUserId, Collection<UUID> departmentIds, Pageable pageable);

    /** A recipient's open notifications in the given departments. */
    Page<Notification> findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull(
            UUID recipientUserId, Collection<UUID> departmentIds, Pageable pageable);

    /*
     * Keyset pages of the list (plan M1.13): the same two states as the offset pages above, as derived queries with
     * Spring Data's scrolling API (a Window from a KeysetScrollPosition, the given sort and a limit). Spring Data adds
     * the keyset predicate for the position, orders by the sort (created_at desc, id desc) and reads limit + 1 rows to
     * tell whether there are more. Each state has one method per side of the cursor, whose bound on the time is the
     * redundant bound that keeps the read to one range of the V25 index from the cursor: "after" reads the rows created
     * at or before the cursor's time, "before" the rows created at or after it.
     */

    /** {@link #findByRecipientUserIdAndDepartmentIdIn} after a position (the rows at or before its time). */
    Window<Notification> findByRecipientUserIdAndDepartmentIdInAndCreatedAtLessThanEqual(
            UUID recipientUserId,
            Collection<UUID> departmentIds,
            Instant createdAt,
            ScrollPosition position,
            Sort sort,
            Limit limit);

    /** {@link #findByRecipientUserIdAndDepartmentIdIn} before a position (the rows at or after its time). */
    Window<Notification> findByRecipientUserIdAndDepartmentIdInAndCreatedAtGreaterThanEqual(
            UUID recipientUserId,
            Collection<UUID> departmentIds,
            Instant createdAt,
            ScrollPosition position,
            Sort sort,
            Limit limit);

    /** {@link #findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull} after a position. */
    Window<Notification> findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNullAndCreatedAtLessThanEqual(
            UUID recipientUserId,
            Collection<UUID> departmentIds,
            Instant createdAt,
            ScrollPosition position,
            Sort sort,
            Limit limit);

    /** {@link #findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull} before a position. */
    Window<Notification> findByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNullAndCreatedAtGreaterThanEqual(
            UUID recipientUserId,
            Collection<UUID> departmentIds,
            Instant createdAt,
            ScrollPosition position,
            Sort sort,
            Limit limit);

    /** How many notifications a recipient has in the given departments (every state; the totals of a cursor page). */
    long countByRecipientUserIdAndDepartmentIdIn(UUID recipientUserId, Collection<UUID> departmentIds);

    /** How many open notifications a recipient has in the given departments (the header count). */
    long countByRecipientUserIdAndDepartmentIdInAndAcknowledgedAtIsNull(
            UUID recipientUserId, Collection<UUID> departmentIds);

    /** One of the recipient's notifications, locked for the acknowledgement (concurrent acknowledgements queue). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Notification> findByIdAndRecipientUserIdAndDepartmentIdIn(
            UUID id, UUID recipientUserId, Collection<UUID> departmentIds);
}
