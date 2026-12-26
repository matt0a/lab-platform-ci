package gy.gov.moh.nphrl.labplatform.shared;

import java.util.List;
import java.util.UUID;

/**
 * An answer that shows one page of patient-level records, and states its own audit facts (main-application plan,
 * section 5d, part (c); step M4.5a). {@code identity.ReadAudit.list} counts {@link #auditedItems()}, checks every item's
 * kind and department, and records the parent, if the kind of read has one.
 *
 * <p>{@link #auditedItems()} returns the page's own list component, the same instance, so the count written is the count
 * served. As for {@link AuditedRecord}, no method name begins with {@code get} or {@code is}, so the JSON is the page's
 * components only.
 *
 * @param <E> the record type of the page's items
 */
public interface AuditedPage<E extends AuditedRecord> {

    /** The page's items: its own list component. */
    List<E> auditedItems();

    /** The id of the record the page belongs to, for a kind of read that has one; null by default. */
    default UUID auditedParentId() {
        return null;
    }

    /** The kind of that record; null by default. */
    default AuditedEntityType auditedParentType() {
        return null;
    }
}
