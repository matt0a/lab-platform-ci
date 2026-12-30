package gy.gov.moh.nphrl.labplatform.shared;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

/**
 * Whether a record is real or synthetic: the value of an {@code is_synthetic} column (main-application plan, section
 * 5d, step M4.30; register item 185). It is a type and not a {@code boolean} so that no code can write the flag as a
 * literal: the two values are package-private, the constructor is private and no public method takes a
 * {@code boolean}, so outside {@code shared} the compiler refuses every way of naming or making one. It is a class and
 * not an enum because an enum's constants are public wherever its type is.
 *
 * <p>A value comes from one of these places only: what the installation says of itself ({@link InstallationData}), a
 * stored row ({@link #stored(ResultSet)}, or an entity's column through {@link DbConverter}), or another record, whose
 * value is copied; and, until the import asks the installation too (register item 185), the profiles' rule through
 * {@link SyntheticProfiles#provenance}. That no other code uses these doors is not checked before step M4.34b's rule.
 * There are exactly two objects, so the default {@code equals} compares them rightly.
 */
public final class Provenance {

    /** A record of a real installation. */
    static final Provenance REAL = new Provenance(false);

    /** A record of made-up data. */
    static final Provenance SYNTHETIC = new Provenance(true);

    /** The label of the column, in every table that has the flag. */
    private static final String COLUMN = "is_synthetic";

    /** The named parameter of a native statement; no other class names it, so only this type can be bound to it. */
    private static final String PARAMETER = "provenance";

    private final boolean synthetic;

    private Provenance(boolean synthetic) {
        this.synthetic = synthetic;
    }

    /** For readers only: the answer cannot be turned back into a {@link Provenance}. */
    public boolean synthetic() {
        return synthetic;
    }

    /**
     * The flag of a stored row: its column labelled {@code is_synthetic}, and no other.
     *
     * @throws IllegalStateException if the column is SQL null, which says neither
     */
    public static Provenance stored(ResultSet row) throws SQLException {
        boolean stored = row.getBoolean(COLUMN);
        if (row.wasNull()) {
            throw new IllegalStateException("The stored row does not say whether it is synthetic.");
        }
        return of(stored);
    }

    /** Sets the named parameter {@code provenance} of a native statement to this value. */
    public StatementSpec bindTo(StatementSpec statement) {
        return statement.param(PARAMETER, synthetic);
    }

    private static Provenance of(boolean synthetic) {
        return synthetic ? SYNTHETIC : REAL;
    }

    /**
     * Maps the flag to the entities' {@code boolean} column. It is a door as well: given {@code Boolean.TRUE}, it would
     * make a value from a literal. So only Hibernate, through the mapping, may construct or call it; no application code
     * does, this module's included, neither by this type nor through {@link AttributeConverter}.
     */
    @Converter(autoApply = true)
    static class DbConverter implements AttributeConverter<Provenance, Boolean> {

        @Override
        public Boolean convertToDatabaseColumn(Provenance provenance) {
            return provenance == null ? null : provenance.synthetic;
        }

        @Override
        public Provenance convertToEntityAttribute(Boolean stored) {
            return stored == null ? null : of(stored);
        }
    }
}
