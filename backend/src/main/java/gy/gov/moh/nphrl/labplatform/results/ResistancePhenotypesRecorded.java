package gy.gov.moh.nphrl.labplatform.results;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A result was entered whose isolates carry at least one resistance phenotype (plan S3b.11, D73): a fact stated by
 * {@code results}; which phenotype is alertable ({@code CRE}) is decided by {@code alerts}. Published by result entry
 * only (an architecture test pins that only {@code ResultService} constructs it), in the entry transaction, after the
 * isolates were saved and <em>before</em> {@link ResultRecorded}; never by the synthetic seed, so seeded cultures raise
 * no alert.
 *
 * <p>It is serialised into the event publication registry and may appear in registry logs, so it carries ids, codes and
 * a time only: no sample id, patient code, accession number, facility, organism, actor or value.
 *
 * @param eventId a UUIDv7 of this event, distinct from the {@code eventId} of the same save's {@link ResultRecorded}
 * @param phenotypes the distinct phenotype codes over all the result's isolates (e.g. {@code CRE}, {@code ESBL}),
 *     sorted; never empty
 * @param occurredAt when the result was entered (UTC)
 */
public record ResistancePhenotypesRecorded(
        UUID eventId,
        UUID resultId,
        UUID departmentId,
        UUID testDefinitionId,
        List<String> phenotypes,
        Instant occurredAt) {

    /** A phenotype code as the culture form stores it: upper-case letters and digits, never free text. */
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,15}");

    public ResistancePhenotypesRecorded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(resultId, "resultId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(phenotypes, "phenotypes");
        Objects.requireNonNull(occurredAt, "occurredAt");
        TreeSet<String> distinct = new TreeSet<>();
        for (String code : phenotypes) {
            if (code == null || !CODE.matcher(code).matches()) {
                throw new IllegalArgumentException("A phenotype must be a code.");
            }
            distinct.add(code);
        }
        if (distinct.isEmpty()) {
            throw new IllegalArgumentException("At least one phenotype is required.");
        }
        phenotypes = List.copyOf(distinct);
    }
}
