package gy.gov.moh.nphrl.labplatform.analytics;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Guards shared by the statistics records: inputs must be finite, outputs are finite or null. */
final class Finite {

    private Finite() {}

    /** {@code value} if it is finite, otherwise null (undefined or not representable as a double). */
    static Double orNull(double value) {
        return Double.isFinite(value) ? value : null;
    }

    /** Rejects a non-finite input value. */
    static double require(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be a finite number");
        }
        return value;
    }

    /** Rejects a non-null, non-finite record component. */
    static void requireFiniteOrNull(Double value, String name) {
        if (value != null && !Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite or null");
        }
    }

    /**
     * The decimal value of a number: {@link BigDecimal} as is, integers exactly, floating-point values by their
     * shortest decimal representation ({@link BigDecimal#valueOf(double)}, so {@code 0.1} stays {@code 0.1}).
     */
    static BigDecimal decimal(Number value, String name) {
        return switch (value) {
            case BigDecimal decimal -> decimal;
            case BigInteger integer -> new BigDecimal(integer);
            case Long l -> BigDecimal.valueOf(l);
            case Integer i -> BigDecimal.valueOf(i);
            case Short s -> BigDecimal.valueOf(s);
            case Byte b -> BigDecimal.valueOf(b);
            default -> BigDecimal.valueOf(require(value.doubleValue(), name));
        };
    }

    /** The double nearest to {@code value}; rejects values outside the double range. */
    static double toDouble(BigDecimal value, String name) {
        double converted = value.doubleValue();
        if (!Double.isFinite(converted)) {
            throw new IllegalArgumentException(name + " is outside the range of a double");
        }
        return converted;
    }
}
