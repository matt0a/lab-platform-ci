package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import java.io.IOException;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.type.descriptor.java.JavaType;
import org.hibernate.type.format.FormatMapper;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;

/**
 * How Hibernate reads and writes {@code jsonb} columns ({@code result.attributes}, form schemas, stored idempotent
 * responses): Hibernate's Jackson 3 mapper, configured for <b>exact decimals</b>. Named in {@code application.yaml}
 * ({@code hibernate.type.json_format_mapper}), so the full application and JPA test slices use the same one.
 *
 * <p>Hibernate's default Jackson 3 mapper reads floating-point numbers as {@code double}, so an attribute of
 * {@code 6.100000000000000000000000000001} came back as {@code 6.1}: a result read later disagreed with the response
 * of its entry, with its exact {@code value_numeric} and with its flag (Codex review of S1.8). This one reads them as
 * {@link java.math.BigDecimal} (the same setting as the request reader) and writes {@code BigDecimal} values as they
 * are, so PostgreSQL's exact {@code numeric} inside {@code jsonb} is kept both ways. Integers are exact anyway (int,
 * long or BigInteger as needed).
 */
public final class ExactDecimalJsonFormatMapper implements FormatMapper {

    private final FormatMapper delegate = new Jackson3JsonFormatMapper(ExactJson.mapper());

    /** Instantiated by Hibernate from its class name. */
    public ExactDecimalJsonFormatMapper() {}

    @Override
    public <T> T fromString(CharSequence charSequence, JavaType<T> javaType, WrapperOptions wrapperOptions) {
        return delegate.fromString(charSequence, javaType, wrapperOptions);
    }

    @Override
    public <T> String toString(T value, JavaType<T> javaType, WrapperOptions wrapperOptions) {
        return delegate.toString(value, javaType, wrapperOptions);
    }

    @Override
    public boolean supportsSourceType(Class<?> sourceType) {
        return delegate.supportsSourceType(sourceType);
    }

    @Override
    public boolean supportsTargetType(Class<?> targetType) {
        return delegate.supportsTargetType(targetType);
    }

    @Override
    public <T> void writeToTarget(T value, JavaType<T> javaType, Object target, WrapperOptions options)
            throws IOException {
        delegate.writeToTarget(value, javaType, target, options);
    }

    @Override
    public <T> T readFromSource(JavaType<T> javaType, Object source, WrapperOptions options) throws IOException {
        return delegate.readFromSource(javaType, source, options);
    }
}
