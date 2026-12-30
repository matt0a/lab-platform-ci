package gy.gov.moh.nphrl.labplatform.config.internal;

/** How a test reports its result ({@code test_definition.result_type}). */
public enum ResultType {
    /** A measured value in {@code result.value_numeric}, e.g. glucose in mmol/L. */
    NUMERIC,
    /** A coded interpretation, e.g. {@code POS}/{@code NEG}/{@code EQV}. */
    QUALITATIVE
}
