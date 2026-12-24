package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Field;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * The results module's {@link ImportedResults} (main-application plan S5.8). The test is resolved by the rule typed
 * entry uses ({@link ResultBuilding#offeredForm}); the compared fields are the form's importable projection without
 * {@code released_at} (plan 5c (b), (e)); the live results are read in one statement through
 * {@link ResultRepository#findLive} (the department filter and the explicit department, inside the caller's
 * transaction), as projections, so no entity enters the persistence context of the caller's transaction.
 */
@Service
class ImportedResultsAdapter implements ImportedResults {

    static final String RELEASED_AT = "released_at";

    private final ResultBuilding building;
    private final ResultForms forms;
    private final ResultRepository results;

    ImportedResultsAdapter(ResultBuilding building, ResultForms forms, ResultRepository results) {
        this.building = building;
        this.forms = forms;
        this.results = results;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public List<Classified> classify(UUID departmentId, String testCode, List<Row> rows) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!AccessContextHolder.require().canSeeDepartment(departmentId)) {
            throw new AccessDeniedException(ResultService.NOT_PERMITTED);
        }
        ResultForm form = building.offeredForm(departmentId, testCode);
        List<String> fields = new ArrayList<>();
        for (Field field : forms.importProjection(form).fields()) {
            if (!field.name().equals(RELEASED_AT)) {
                fields.add(field.name());
            }
        }
        Map<UUID, Integer> rowsPerSample = new HashMap<>();
        Set<UUID> sampleIds = new LinkedHashSet<>();
        for (Row row : rows) {
            rowsPerSample.merge(row.sampleId(), 1, Integer::sum);
            sampleIds.add(row.sampleId());
        }
        Map<UUID, LiveResult> live = new HashMap<>();
        if (!sampleIds.isEmpty()) {
            for (LiveResult result : results.findLive(departmentId, form.testDefinitionId(), sampleIds)) {
                live.put(result.sampleId(), result);
            }
        }
        List<Classified> classified = new ArrayList<>(rows.size());
        for (Row row : rows) {
            classified.add(classify(row, rowsPerSample, live, fields));
        }
        return classified;
    }

    private static Classified classify(
            Row row, Map<UUID, Integer> rowsPerSample, Map<UUID, LiveResult> live, List<String> fields) {
        if (rowsPerSample.get(row.sampleId()) > 1) {
            return new Classified(row.rowNo(), RowClass.DUPLICATE_IN_FILE, null, null, List.of());
        }
        LiveResult result = live.get(row.sampleId());
        if (result == null) {
            return new Classified(row.rowNo(), RowClass.NEW, null, null, List.of());
        }
        JsonNode values = row.attributes();
        List<String> different = new ArrayList<>();
        for (String field : fields) {
            if (!equal(values.get(field), result.attributes().get(field))) {
                different.add(field);
            }
        }
        return new Classified(
                row.rowNo(),
                different.isEmpty() ? RowClass.SAME : RowClass.DIFFERENT,
                result.id(),
                result.version(),
                different);
    }

    /** Equal as canonical JSON; absent on both sides is equal, absent on one side is not. */
    private static boolean equal(JsonNode fromFile, JsonNode recorded) {
        if (fromFile == null || recorded == null) {
            return fromFile == null && recorded == null;
        }
        return CanonicalJson.write(fromFile).equals(CanonicalJson.write(recorded));
    }
}
