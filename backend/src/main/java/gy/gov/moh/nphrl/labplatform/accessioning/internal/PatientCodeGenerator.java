package gy.gov.moh.nphrl.labplatform.accessioning.internal;

/**
 * Source of new patient codes (plan S1.13b, D40 demo version): a random {@code P-XXXXXX} code, never derived from
 * personal details. The caller checks uniqueness (the insert) and asks again on a collision. Implemented by
 * {@link SecurePatientCodeGenerator}; an interface so tests can force collisions.
 */
public interface PatientCodeGenerator {

    /** A new random code matching {@link Patient#PATIENT_CODE}; not necessarily unused. */
    String next();
}
