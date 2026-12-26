package gy.gov.moh.nphrl.labplatform.config.internal;

/**
 * Sensitivity tier of a department ({@code department.sensitivity}). Both MVP departments are standard; the
 * config files spell it in lowercase ({@code "standard"}), the loader maps it.
 */
public enum Sensitivity {
    STANDARD,
    SENSITIVE
}
