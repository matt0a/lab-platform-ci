package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Field;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ImportBatchContext;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.results.internal.ImportWriteJdbc.Action;
import gy.gov.moh.nphrl.labplatform.results.internal.ImportWriteJdbc.Locked;
import gy.gov.moh.nphrl.labplatform.results.internal.ImportWriteJdbc.Written;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * The results module's {@link ImportedResults} (main-application plan S5.8 and S5.9b). The test is resolved by the rule
 * typed entry uses ({@link ResultBuilding#offeredForm}).
 *
 * <ul>
 *   <li><b>Classify</b> (S5.8): the compared fields are the form's importable projection without {@code released_at}
 *       (plan 5c (b), (e)); the live results are read in one statement through {@link ResultRepository#findLive} (the
 *       department filter and the explicit department, inside the caller's transaction), as projections, so no entity
 *       enters the persistence context of the caller's transaction.
 *   <li><b>Insert</b> (S5.9b): each result built with {@link ResultBuilding} exactly as typed entry builds it
 *       ({@code ResultService.enterOnce}): the value columns and the flag from the form, the patient's sex and the
 *       version's ranges; {@code received_at} from the sample; status {@code ENTERED}. Only {@code entered_by} (the
 *       context's actor), {@code released_at} (the row's), {@code recorded_event_id} (null: no {@code ResultRecorded}
 *       is published) and {@code is_synthetic} (the context's, never the installation's stamp) differ; one
 *       {@code INSERTED} manifest row per result ({@link ImportWriteJdbc}).
 *   <li><b>Delete</b> (S5.9b, plan 5c (g)): all or nothing. Every result the load inserted must still exist at the
 *       version written and still look like a result the load wrote (the load's test, no {@code recorded_event_id},
 *       the load's flag: the manifest is not trusted alone), and no {@code alert_event} or {@code result_isolate} row
 *       may refer to it; otherwise nothing is written and the counts say why (a result that no longer looks loaded
 *       counts as changed). Then the results go with their components, and one {@code DELETED} manifest row per
 *       result is written.
 * </ul>
 *
 * Classify requires {@code RESULT_READ} in the department. Insert and delete run only inside the caller's transaction
 * ({@code MANDATORY}) and in a department task scope of exactly the context's department holding {@code RESULT_ENTER},
 * checked before any statement ({@link ImportWriteJdbc#requireJobScope}); an insert of a load whose flag is not this
 * installation's is refused right after ({@link #LOAD_OF_ANOTHER_KIND}; section 5d, step M4.33). Nothing
 * here logs; every refusal has a fixed text naming no sample, value, row or person.
 */
@Service
class ImportedResultsService implements ImportedResults {

    static final String RELEASED_AT = "released_at";

    /** A load staged under one statement of the installation, accepted under another. */
    static final String LOAD_OF_ANOTHER_KIND =
            "The load's synthetic flag is not this installation's; no result is written.";

    static final String NO_ROWS = "An accept inserts at least one result.";

    static final String NOT_THE_LOADS_TEST = "The form is not the load's test.";

    static final String ISOLATES_NOT_LOADED = "A test with isolates is not loaded from a file.";

    static final String SAMPLE_NOT_IN_DEPARTMENT = "A row's sample is not one of the department's.";

    static final String VALUES_NOT_VALID = "A row's values do not meet the test's form.";

    static final String NO_RELEASE_TIME = "A loaded result has a release time.";

    static final String NOTHING_INSERTED = "The load inserted no result.";

    private final ResultBuilding building;
    private final ResultForms forms;
    private final ResultRepository results;
    private final SampleLookup samples;
    private final ImportWriteJdbc writes;
    private final InstallationData installation;
    private final Clock clock = Clock.systemUTC();

    ImportedResultsService(
            ResultBuilding building,
            ResultForms forms,
            ResultRepository results,
            SampleLookup samples,
            ImportWriteJdbc writes,
            InstallationData installation) {
        this.building = building;
        this.forms = forms;
        this.results = results;
        this.samples = samples;
        this.writes = writes;
        this.installation = installation;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public List<Classified> classify(UUID departmentId, String testCode, List<Row> rows) {
        Objects.requireNonNull(departmentId, "departmentId");
        // RESULT_READ in the department, as the module's other reads (ResultService); seeing the department is not
        // enough since M3.4 (a Viewer sees it with DASHBOARD_READ only; Errata 2 to section 5a, H1).
        AccessContextHolder.require().requireDepartment(departmentId, Permission.RESULT_READ);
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

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> insertNew(ImportBatchContext context, List<Row> rows) {
        Objects.requireNonNull(context, "context");
        UUID departmentId = context.departmentId();
        ImportWriteJdbc.requireJobScope(departmentId);
        if (context.provenance() != installation.provenance()) {
            throw new IllegalStateException(LOAD_OF_ANOTHER_KIND);
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(NO_ROWS);
        }
        ResultForm form = loadsForm(context);
        Map<UUID, SampleRef> byId = samplesOf(departmentId, rows);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<Result> built = new ArrayList<>(rows.size());
        for (Row row : rows) {
            SampleRef sample = byId.get(row.sampleId());
            if (sample == null) {
                throw new IllegalStateException(SAMPLE_NOT_IN_DEPARTMENT);
            }
            if (row.releasedAt() == null) {
                throw new IllegalArgumentException(NO_RELEASE_TIME);
            }
            JsonNode attributes = row.attributes();
            if (!forms.validate(form, attributes).isEmpty()) {
                throw new IllegalArgumentException(VALUES_NOT_VALID);
            }
            // The value-column and flag rules, as typed entry applies them (ResultBuilding, S5.8).
            ResultValue value = building.value(form, attributes, sample.patientSex());
            Result result = new Result(
                    sample.id(),
                    departmentId,
                    sample.receivedAt(),
                    form.testDefinitionId(),
                    form.formSchemaId(),
                    value,
                    attributes,
                    context.actorId(),
                    now,
                    context.provenance());
            result.release(row.releasedAt());
            built.add(result);
        }
        List<Result> saved = results.saveAllAndFlush(built);
        List<UUID> ids = new ArrayList<>(saved.size());
        List<Written> written = new ArrayList<>(saved.size());
        for (Result result : saved) {
            ids.add(result.getId());
            written.add(new Written(result.getId(), result.getVersion()));
        }
        writes.write(context, Action.INSERTED, written, now);
        return ids;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Reversal deleteInserted(ImportBatchContext context) {
        Objects.requireNonNull(context, "context");
        UUID departmentId = context.departmentId();
        ImportWriteJdbc.requireJobScope(departmentId);
        List<Written> inserted = writes.inserted(context);
        if (inserted.isEmpty()) {
            throw new IllegalStateException(NOTHING_INSERTED);
        }
        List<UUID> ids = inserted.stream().map(Written::resultId).toList();
        Map<UUID, Locked> live = new HashMap<>();
        for (Locked locked : writes.lockLive(context, ids)) {
            live.put(locked.resultId(), locked);
        }
        int missing = 0;
        int changed = 0;
        List<Written> found = new ArrayList<>(inserted.size());
        for (Written written : inserted) {
            Locked now = live.get(written.resultId());
            if (now == null) {
                missing++;
            } else {
                // Moved since the load wrote it, or not a result the load could have written (another test, an
                // event, another flag, entered at another instant than its manifest row was written): the manifest
                // is not trusted alone (privacy review of unit S5-U3, note 4; confirm round, finding 3).
                if (now.version() != written.version() || !now.loaded()) {
                    changed++;
                }
                found.add(new Written(written.resultId(), now.version()));
            }
        }
        int referenced = writes.referenced(departmentId, ids).size();
        if (missing > 0 || changed > 0 || referenced > 0) {
            return new Reversal(0, changed, missing, referenced);
        }
        int deleted = writes.deleteWithComponents(departmentId, ids);
        if (deleted != ids.size()) {
            throw new IllegalStateException("a locked result was not deleted");
        }
        writes.write(context, Action.DELETED, found, clock.instant().truncatedTo(ChronoUnit.MICROS));
        return new Reversal(deleted, 0, 0, 0);
    }

    /** The test's current form, which must be the load's test, offered and not retired; never one with isolates. */
    private ResultForm loadsForm(ImportBatchContext context) {
        TestLabel label = forms.labels(context.departmentId()).tests().get(context.testDefinitionId());
        if (label == null) {
            throw new IllegalStateException(NOT_THE_LOADS_TEST);
        }
        ResultForm form = building.offeredForm(context.departmentId(), label.code());
        if (!form.testDefinitionId().equals(context.testDefinitionId())) {
            throw new IllegalStateException(NOT_THE_LOADS_TEST);
        }
        if (form.isolatesField() != null) {
            throw new IllegalArgumentException(ISOLATES_NOT_LOADED);
        }
        return form;
    }

    /**
     * The department's samples of {@code rows}, by id, through accessioning's public lookups (the department filter,
     * then the department's samples by number): a sample of another department is absent. The numbers are held here
     * only to look the samples up, never kept, logged or returned.
     */
    private Map<UUID, SampleRef> samplesOf(UUID departmentId, List<Row> rows) {
        Set<UUID> sampleIds = new LinkedHashSet<>();
        rows.forEach(row -> sampleIds.add(row.sampleId()));
        Map<UUID, SampleRef> byId = new HashMap<>();
        for (SampleRef sample : samples.findAllInDepartment(
                        departmentId, samples.accessionNumbers(sampleIds).values())
                .values()) {
            byId.put(sample.id(), sample);
        }
        return byId;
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
