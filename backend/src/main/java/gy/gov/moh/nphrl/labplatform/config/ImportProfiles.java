package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The import profiles: one reviewed configuration file per importable test, whose columns are the test's template
 * (main-application plan 5c (a), (c), S5.4). Read from {@code config/imports/<department>/<test>.v<n>.json},
 * checked against the department files and the forms, and resolved (department and test ids) at start, before the
 * server accepts requests; afterwards held in memory, so a lookup touches no database. A change takes effect at the
 * next start. A test configuration may replace this bean.
 *
 * <p>A profile's columns are {@code accession_no}, then {@code <test>.<field>} for each field of the importable
 * projection of the form version it was made from, in the form's order, then {@code <test>.released_at}, required.
 */
public interface ImportProfiles {

    /**
     * Whether the test may be loaded from a file, and with which profile: {@link Availability#OFFERED} with the test's
     * current profile (its newest version, made from the test's current form version); {@link Availability#TEST_RETIRED}
     * for a test retired in its department file; {@link Availability#NOT_OFFERED} for anything else (an unknown
     * department or test, a test whose form is not importable, or one without a profile).
     */
    Lookup find(String departmentCode, String testCode);

    /** Every profile version loaded, by department, test and version. */
    List<ImportProfile> all();

    /**
     * The id of the department {@code departmentCode}, for every department the department files name, whether or not
     * a profile names it, as the configuration load resolved it at start (main-application plan 5c, Erratum 4, E93
     * New (1), point 1; S5.10g); empty for a code the files do not name (a department added after start has none until
     * the next start). No database is read.
     */
    Optional<UUID> departmentIdOf(String departmentCode);

    /** The answer of {@link #find}. */
    enum Availability {
        OFFERED,
        TEST_RETIRED,
        NOT_OFFERED
    }

    /**
     * @param profile the current profile when {@link Availability#OFFERED}; empty otherwise
     */
    record Lookup(Availability availability, Optional<ImportProfile> profile) {

        public Lookup {
            Objects.requireNonNull(availability, "availability");
            Objects.requireNonNull(profile, "profile");
            if ((availability == Availability.OFFERED) != profile.isPresent()) {
                throw new IllegalArgumentException("a profile comes with OFFERED, and only with it");
            }
        }

        public static Lookup offered(ImportProfile profile) {
            return new Lookup(Availability.OFFERED, Optional.of(profile));
        }

        public static Lookup of(Availability availability) {
            return new Lookup(availability, Optional.empty());
        }
    }

    /** The kinds of file a profile reads. CSV only in this version (plan 5c (c); XLSX is part 2, D245). */
    enum FileKind {
        CSV
    }

    /** What a column holds. */
    enum ColumnType {
        /** The sample's accession number: always the first column. */
        ACCESSION_NO,
        NUMBER,
        INTEGER,
        /** A code of the field's {@code enum}, or its configured label. */
        ENUM,
        /** A code of a reviewed pattern (the kit lot). */
        CODE,
        DATE,
        /** A time in the form {@code YYYY-MM-DD HH:MM} (seconds allowed), Guyana time: {@code released_at}. */
        DATE_TIME,
        BOOLEAN
    }

    /**
     * One profile version.
     *
     * @param version the profile's version ({@code v<n>} in its file name)
     * @param formVersion the version of the test's form it was made from
     * @param columns in file order: {@code accession_no}, the projection's fields, {@code released_at}
     */
    record ImportProfile(
            String departmentCode,
            UUID departmentId,
            String testCode,
            UUID testDefinitionId,
            int version,
            int formVersion,
            FileKind fileKind,
            List<Column> columns) {

        public ImportProfile {
            Objects.requireNonNull(departmentCode, "departmentCode");
            Objects.requireNonNull(testCode, "testCode");
            Objects.requireNonNull(fileKind, "fileKind");
            columns = List.copyOf(columns);
        }

        /** The header texts, in order: what the first row of a file must be. */
        public List<String> headers() {
            return columns.stream().map(Column::header).toList();
        }
    }

    /**
     * One column of a profile.
     *
     * @param header the text of the column's header cell: {@code accession_no}, or {@code <test>.<field>}
     * @param field the field the column fills: {@code accession_no}, a field of the form, or {@code released_at}
     * @param required true if a row must have a value in it
     * @param enumCodes for {@link ColumnType#ENUM}: the field's codes, as text; else empty
     * @param enumLabels for {@link ColumnType#ENUM}: code to its configured label; else empty
     * @param pattern for {@link ColumnType#CODE}: the field's reviewed pattern; else null
     * @param integer true for a field of JSON type {@code integer} (an {@link ColumnType#INTEGER} column, or an
     *     {@link ColumnType#ENUM} of integer codes such as the RPR titre): its value is an integral JSON number
     */
    record Column(
            String header,
            String field,
            ColumnType type,
            boolean required,
            List<String> enumCodes,
            Map<String, String> enumLabels,
            String pattern,
            boolean integer) {

        public Column {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(type, "type");
            enumCodes = List.copyOf(enumCodes);
            enumLabels = Map.copyOf(enumLabels);
        }

        /** A column with no enum and no pattern; an {@link ColumnType#INTEGER} column is an integer one. */
        public static Column of(String header, String field, ColumnType type, boolean required) {
            return new Column(header, field, type, required, List.of(), Map.of(), null, type == ColumnType.INTEGER);
        }
    }
}
