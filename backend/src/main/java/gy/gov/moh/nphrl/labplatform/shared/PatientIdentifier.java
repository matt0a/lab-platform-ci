package gy.gov.moh.nphrl.labplatform.shared;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a record component or a field that holds a patient identifier: today a patient code or an accession number,
 * later a name (D139) or any field a later stage marks as one (main-application plan, section 5d, part (c); step M4.5).
 *
 * <p>An answer that carries a component marked so is a patient-level read: its controller answers it only after the read
 * has been audited ({@code identity.ReadAudit}). The rules that hold answers to this, rule 1's naming net and rule 2 on
 * declared answer types, are {@code ReadAuditArchitectureTest}'s (steps M4.5b and M4.6, the same unit). An entity field
 * gets it too, because it marks where an identifier is stored.
 *
 * <p>A bare annotation, kept in {@code shared} so that every module can mark its records without depending on
 * {@code identity}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD})
public @interface PatientIdentifier {}
