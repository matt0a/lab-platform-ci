package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.Arrays;

/**
 * A patient's age band ({@code patient.age_band}): stored instead of a date of birth. The database codes
 * ({@code 0-4} ... {@code 65+}) are not valid Java identifiers, so they are mapped by {@link DbConverter}.
 */
public enum AgeBand {
    AGE_0_4("0-4"),
    AGE_5_14("5-14"),
    AGE_15_24("15-24"),
    AGE_25_34("25-34"),
    AGE_35_44("35-44"),
    AGE_45_54("45-54"),
    AGE_55_64("55-64"),
    AGE_65_PLUS("65+");

    private final String code;

    AgeBand(String code) {
        this.code = code;
    }

    /** The stored and displayed code, e.g. {@code 25-34}. */
    public String code() {
        return code;
    }

    public static AgeBand fromCode(String code) {
        return Arrays.stream(values())
                .filter(band -> band.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown age band: " + code));
    }

    /** Maps {@link AgeBand} to its code in {@code patient.age_band}. */
    @Converter(autoApply = true)
    public static class DbConverter implements AttributeConverter<AgeBand, String> {

        @Override
        public String convertToDatabaseColumn(AgeBand band) {
            return band == null ? null : band.code;
        }

        @Override
        public AgeBand convertToEntityAttribute(String code) {
            return code == null ? null : fromCode(code);
        }
    }
}
