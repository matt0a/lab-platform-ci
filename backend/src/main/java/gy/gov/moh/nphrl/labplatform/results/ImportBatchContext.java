package gy.gov.moh.nphrl.labplatform.results;

import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import java.util.Objects;
import java.util.UUID;

/**
 * What the results module needs of a load to write or remove its results (main-application plan 5c (f), finding 9;
 * Erratum 2, E43): an immutable record built by the imports module from the locked batch row and passed into every
 * results command ({@link ImportedResults#insertNew}, {@link ImportedResults#deleteInserted}). The results module never
 * reads {@code import_batch} (the module boundary of S5.3), so everything it writes from the load comes from here.
 *
 * @param batchId the load ({@code import_batch.id}); every manifest row names it
 * @param departmentId the load's department; the commands run only in a department task scope of exactly it
 * @param testDefinitionId the load's test
 * @param operationGeneration the load's {@code operation_generation} of the accept or reverse; on every manifest row
 * @param actorId the person who requested the operation (for an accept the batch's {@code accepted_by}, for a reverse
 *     its {@code reversed_by}); an inserted result's {@code entered_by}
 * @param loadedBy the person who loaded the file (the batch's {@code created_by}); every manifest row's
 *     {@code loaded_by} (D272: both count as having entered the result)
 * @param provenance the load's {@code is_synthetic}, from its stored row; set on every result, component and manifest row
 *     it writes, never left to a default
 */
public record ImportBatchContext(
        UUID batchId,
        UUID departmentId,
        UUID testDefinitionId,
        int operationGeneration,
        UUID actorId,
        UUID loadedBy,
        Provenance provenance) {

    public ImportBatchContext {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(loadedBy, "loadedBy");
        Objects.requireNonNull(provenance, "provenance");
        if (operationGeneration < 0) {
            throw new IllegalArgumentException("operationGeneration must not be negative");
        }
    }
}
