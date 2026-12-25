package gy.gov.moh.nphrl.labplatform.shared;

import java.util.UUID;

/**
 * An answer record that shows one patient-level record, and states its own audit facts (main-application plan, section
 * 5d, part (c); step M4.5a). {@code identity.ReadAudit} reads them through this interface, without reflection, so the
 * row records what is served: the record's id, its kind and its department's code.
 *
 * <p><b>The JSON does not change.</b> The method names begin neither with {@code get} nor with {@code is}, so Jackson
 * does not take them as properties: a record implementing this interface is written as its components only. Never
 * rename a method to a getter-like name.
 */
public interface AuditedRecord {

    /** The id of the record shown (the answer's own {@code id}). */
    UUID auditedEntityId();

    /** The kind of record shown. */
    AuditedEntityType auditedEntityType();

    /** The code of the record's department, as the answer shows it (the answer's own {@code department}). */
    String auditedDepartmentCode();
}
