package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabels;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.Constraints;
import gy.gov.moh.nphrl.labplatform.shared.EntryTransactions;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;

/**
 * Result entry, the results list and one result (plan §2.3, §2.4, §2.7, step S1.8).
 *
 * <p><b>Entry</b> needs {@code RESULT_ENTER} in the department named in the body (403 for any other department,
 * existing or not). Then, in this order, nothing written before the last step:
 *
 * <ol>
 *   <li>the test is resolved by code among the department's configured tests (404 otherwise, the same for another
 *       department's test code as for an unknown one); a retired test (S2.15) is 409 "This test is no longer
 *       offered.";
 *   <li>the sample is resolved by accession number within the department (404 otherwise, the same for another
 *       department's sample as for an unknown number);
 *   <li>the form version must be the test's current one: an older stored version is 409 (stale form, reload), a
 *       version the test never had is a 400 field error;
 *   <li>the attributes are validated against that version's JSON Schema (400, one field error per problem, at
 *       {@code attributes/<JSON Pointer>});
 *   <li>one result per test per sample (409 otherwise);
 *   <li>the configured value and interpretation fields are copied to the typed columns, flags are computed from
 *       the version's ranges and the patient's sex ({@link ResultFlag#of}), the result is released at entry (D8),
 *       saved, the entries of the test's isolates field (a Microbiology culture, S3b.4) are saved as
 *       {@link ResultIsolate} rows numbered 1 to 3, each with its susceptibility results (S3b.13) as
 *       {@link ResultIsolateSusceptibility} rows; when those isolates carry any resistance phenotype,
 *       {@link ResistancePhenotypesRecorded} is published (S3b.11: the CRE alert's trigger, delivered after commit),
 *       then {@link ResultRecorded} (the audit log writes its row in this transaction). Result, isolates, their
 *       susceptibility results, audit row and both event publications commit or roll back together.
 * </ol>
 *
 * <p><b>Reads</b> need {@code RESULT_READ}: a department the caller cannot see, and a result of a department where it
 * lacks {@code RESULT_READ}, are 404 exactly like an unknown one; a department's list read in a department the caller
 * sees without {@code RESULT_READ} is 403.
 */
@Service
class ResultService {

    static final String NOT_PERMITTED = "Not permitted in this department.";
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";
    static final String TEST_NOT_FOUND = "Test not found in this department.";
    static final String SAMPLE_NOT_FOUND = "Sample not found in this department.";
    static final String RESULT_NOT_FOUND = "Result not found.";
    static final String STALE_TITLE = "Form out of date";
    static final String STALE_DETAIL =
            "This form version is no longer current. Reload the form and enter the result" + " again.";
    static final String DUPLICATE_TITLE = "Result already recorded";
    static final String DUPLICATE_DETAIL = "This sample already has a result for this test.";

    /**
     * A JSON Pointer made of form field names, array positions and antibiotic codes only (S3b.4: nested paths such as
     * {@code /isolates/0/phenotypes/1}; S3b.13: a susceptibility result such as {@code /isolates/1/susceptibility/CIP});
     * positions are bounded by the request's node limit. Only the pointers of errors on a declared member reach it (an
     * unknown member is reported on the object that holds it), so a submitted code is never echoed back.
     *
     * <p>Since the upper-case segment, this pattern alone no longer stops a submitted member name (one shaped like
     * {@code P_7F3K9Q} would match). Two rules keep names out of every pointer, and this pattern depends on both: (a)
     * {@link #fieldError} reports an {@code additionalProperties} error at the object that holds the unknown member (its
     * location), never at the member, and a {@code required} pointer names a member the form declares; (b)
     * {@code SchemaConventionChecker} requires every object to be closed ({@code additionalProperties: false}) and
     * allows only its listed keywords, so never {@code patternProperties}, {@code unevaluatedProperties} or
     * {@code propertyNames}: a submitted name can reach a validator only as an {@code additionalProperties} error.
     * {@code CultureEntryIT} pins this; change either rule and this pattern must change with it.
     */
    private static final Pattern PLAIN_POINTER =
            Pattern.compile("(/([a-z][a-z0-9_]{0,63}|0|[1-9][0-9]{0,3}|[A-Z][A-Z0-9_]{0,31}))*");

    private final DepartmentDirectory directory;
    private final ResultForms forms;
    private final SampleLookup samples;
    private final ResultRepository results;
    private final ResultIsolateRepository isolates;
    private final ResultIsolateSusceptibilityRepository susceptibilities;
    private final ApplicationEventPublisher events;
    private final IdempotentCreates idempotentCreates;
    private final EntryTransactions entryTransactions;
    private final Clock clock = Clock.systemUTC();

    ResultService(
            DepartmentDirectory directory,
            ResultForms forms,
            SampleLookup samples,
            ResultRepository results,
            ResultIsolateRepository isolates,
            ResultIsolateSusceptibilityRepository susceptibilities,
            ApplicationEventPublisher events,
            IdempotentCreates idempotentCreates,
            EntryTransactions entryTransactions) {
        this.directory = directory;
        this.forms = forms;
        this.samples = samples;
        this.results = results;
        this.isolates = isolates;
        this.susceptibilities = susceptibilities;
        this.events = events;
        this.idempotentCreates = idempotentCreates;
        this.entryTransactions = entryTransactions;
    }

    /**
     * The department named {@code code} if the caller holds {@code RESULT_ENTER} there.
     *
     * @throws AccessDeniedException (403) for any other department, existing or not
     */
    @Transactional(readOnly = true)
    public Department enteringDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        return directory.findAll().stream()
                .filter(department -> department.code().equals(code))
                .filter(department -> access.hasPermission(department.id(), Permission.RESULT_ENTER))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
    }

    /**
     * Enters a result at most once per idempotency key (S1.8b): a retry with the same key gets the stored response;
     * see {@link IdempotentCreates} and the class description for the rules and their order.
     *
     * <p>One transaction with every lock wait bounded by {@code labplatform.entry.lock-timeout} ({@link
     * EntryTransactions}, S2.13): the operation row, the idempotency claim, the result insert with its foreign-key
     * checks and the audit write all wait at most the limit; a wait that hits it rolls everything back and is
     * answered 503 {@code record-busy}.
     */
    public IdempotentCreates.Created<ResultResponse> enter(
            IdempotentCreates.Request idempotency, EnterResultRequest request) {
        return entryTransactions.run(() -> idempotentCreates.create(
                idempotency,
                OperationKind.RESULT,
                () -> enteringDepartment(request.department()).id(),
                () -> enterOnce(request),
                ResultResponse.class,
                ResultResponse::id));
    }

    private ResultResponse enterOnce(EnterResultRequest request) {
        AccessContext access = AccessContextHolder.require();
        UUID actor = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        Department department = enteringDepartment(request.department());
        ResultForm form =
                forms.currentForm(department.id(), request.test()).orElseThrow(() -> Problems.notFound(TEST_NOT_FOUND));
        if (form.retired()) {
            throw Problems.retiredTest();
        }
        SampleRef sample = samples.findInDepartment(department.id(), request.accessionNo())
                .orElseThrow(() -> Problems.notFound(SAMPLE_NOT_FOUND));
        int version = request.formSchemaVersion();
        if (version != form.version()) {
            if (forms.hasVersion(department.id(), form.testDefinitionId(), version)) {
                throw Problems.conflict(STALE_TITLE, STALE_DETAIL);
            }
            throw Problems.invalid("formSchemaVersion", "is not a version of this test's form");
        }
        JsonNode attributes = request.attributes();
        List<AttributeError> schemaErrors = forms.validate(form, attributes);
        if (!schemaErrors.isEmpty()) {
            throw Problems.invalid(
                    schemaErrors.stream().map(ResultService::fieldError).toList());
        }
        if (results.existsBySampleIdAndTestDefinitionId(sample.id(), form.testDefinitionId())) {
            throw Problems.conflict(DUPLICATE_TITLE, DUPLICATE_DETAIL);
        }

        BigDecimal numeric = form.valueField() == null
                ? null
                : attributes
                        .optional(form.valueField())
                        .filter(JsonNode::isNumber)
                        .map(JsonNode::decimalValue)
                        .orElse(null);
        String interpretation = form.interpretationField() == null
                ? null
                : attributes
                        .optional(form.interpretationField())
                        .filter(JsonNode::isString)
                        .map(JsonNode::stringValue)
                        .orElse(null);
        if (numeric == null && interpretation == null) {
            throw Problems.invalid("attributes", "must contain the result");
        }
        Set<ResultFlag> flags = ResultFlag.of(numeric, form.ranges(), sample.patientSex())
                .map(Set::of)
                .orElse(Set.of());

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Result result = new Result(
                sample.id(),
                department.id(),
                sample.receivedAt(),
                form.testDefinitionId(),
                form.formSchemaId(),
                new ResultValue(numeric, null, interpretation, flags),
                attributes,
                actor,
                now);
        // Entry is release in the MVP (D8); never before the sample was received.
        result.release(now.isBefore(sample.receivedAt()) ? sample.receivedAt() : now);
        UUID eventId = UuidV7.next();
        result.recordedBy(eventId);
        try {
            result = results.saveAndFlush(result);
        } catch (DataIntegrityViolationException failure) {
            if (Constraints.violated(failure, "result_sample_test_key")) {
                throw Problems.conflict(DUPLICATE_TITLE, DUPLICATE_DETAIL);
            }
            throw failure;
        }
        SortedSet<String> phenotypes = saveIsolates(result, form, attributes);
        if (!phenotypes.isEmpty()) {
            // S3b.11: published before ResultRecorded, so a failure at ResultRecorded rolls this publication back too.
            events.publishEvent(new ResistancePhenotypesRecorded(
                    UuidV7.next(),
                    result.getId(),
                    department.id(),
                    form.testDefinitionId(),
                    List.copyOf(phenotypes),
                    now));
        }
        events.publishEvent(new ResultRecorded(
                eventId,
                result.getId(),
                department.id(),
                form.testDefinitionId(),
                sample.id(),
                form.version(),
                List.of(FlagColumns.toColumn(result.getFlags())),
                sample.receivedAt(),
                actor,
                now));
        TestLabel label = new TestLabel(
                form.testCode(), form.testName(), form.numeric(), form.unit(), form.displayDecimals(), form.retired());
        return response(result, department.code(), sample.accessionNo(), label, form.version());
    }

    /**
     * The entries of the test's isolates field as {@code result_isolate} rows, numbered from 1 in the order entered
     * (S3b.4); nothing for a test without one or a result without isolates. The attributes were validated against the
     * form, which allows at most three entries, each with an organism code, the screen flag and distinct phenotypes
     * (only with a complete screen). Each entry's {@code susceptibility} members (S3b.13: antibiotic code to S, I or R,
     * only antibiotics on the organism's panel, as the form's rules allow) are then saved as
     * {@code result_isolate_susceptibility} rows of that isolate, as recorded; an absent member was not tested.
     *
     * @return the distinct phenotype codes over the saved isolates, sorted; empty when there are none (S3b.11)
     */
    private SortedSet<String> saveIsolates(Result result, ResultForm form, JsonNode attributes) {
        SortedSet<String> recorded = new TreeSet<>();
        if (form.isolatesField() == null) {
            return recorded;
        }
        JsonNode entries = attributes.path(form.isolatesField());
        if (!entries.isArray() || entries.isEmpty()) {
            return recorded;
        }
        List<ResultIsolate> rows = new ArrayList<>();
        int position = 1;
        for (JsonNode entry : entries) {
            List<String> phenotypes = new ArrayList<>();
            entry.path("phenotypes").forEach(phenotype -> phenotypes.add(phenotype.asString()));
            rows.add(new ResultIsolate(
                    result,
                    position++,
                    entry.path("organism").asString(),
                    entry.path("screen_complete").booleanValue(),
                    phenotypes));
        }
        List<ResultIsolate> saved = isolates.saveAllAndFlush(rows);
        saved.forEach(isolate -> recorded.addAll(isolate.getPhenotypes()));
        List<ResultIsolateSusceptibility> letters = new ArrayList<>();
        for (int i = 0; i < saved.size(); i++) {
            ResultIsolate isolate = saved.get(i);
            entries.get(i)
                    .path("susceptibility")
                    .properties()
                    .forEach(letter -> letters.add(new ResultIsolateSusceptibility(
                            isolate, letter.getKey(), letter.getValue().asString())));
        }
        if (!letters.isEmpty()) {
            susceptibilities.saveAllAndFlush(letters);
        }
        return recorded;
    }

    /** One page of a department's results; see {@link ResultListQuery}. */
    @Transactional(readOnly = true)
    public ResultPageResponse list(ResultListQuery query) {
        Department department = readableDepartment(query.department());
        Specification<Result> filter =
                (root, criteria, builder) -> builder.equal(root.get("departmentId"), department.id());
        if (query.test() != null) {
            // A retired test's code is a valid filter (S2.15): old links still list its stored results.
            ResultForm form = forms.currentForm(department.id(), query.test())
                    .orElseThrow(() -> Problems.notFound(TEST_NOT_FOUND));
            filter = filter.and(
                    (root, criteria, builder) -> builder.equal(root.get("testDefinitionId"), form.testDefinitionId()));
        }
        if (query.status() != null) {
            filter = filter.and((root, criteria, builder) -> builder.equal(root.get("status"), query.status()));
        }
        if (query.from() != null) {
            filter = filter.and(
                    (root, criteria, builder) -> builder.greaterThanOrEqualTo(root.get("receivedAt"), query.from()));
        }
        if (query.to() != null) {
            filter = filter.and((root, criteria, builder) -> builder.lessThan(root.get("receivedAt"), query.to()));
        }
        List<Result> rows;
        long totalItems;
        String nextCursor;
        String previousCursor;
        if (query.cursor() == null) {
            // The first page (M1.19: there are no page numbers): the first size rows in the list's order, nothing
            // before them.
            Sort.Direction direction = query.ascending() ? Sort.Direction.ASC : Sort.Direction.DESC;
            Page<Result> first =
                    results.findAll(filter, PageRequest.of(0, query.size(), Sort.by(direction, "receivedAt", "id")));
            rows = first.getContent();
            totalItems = first.getTotalElements();
            nextCursor = !rows.isEmpty() && first.hasNext() ? text(afterRow(rows.getLast())) : null;
            previousCursor = null;
        } else {
            Window<Result> window = scroll(filter, query.ascending(), query.cursor(), query.size());
            rows = window.getContent();
            totalItems = results.count(filter);
            if (rows.isEmpty()) {
                nextCursor = null;
                previousCursor = null;
            } else if (query.cursor().direction() == KeysetCursor.Direction.AFTER) {
                // Window.hasNext() is "more rows in the reading direction" (Spring Data reads size + 1).
                nextCursor = window.hasNext() ? text(afterRow(rows.getLast())) : null;
                previousCursor = anyBeyond(filter, query.ascending(), beforeRow(rows.getFirst()));
            } else {
                previousCursor = window.hasNext() ? text(beforeRow(rows.getFirst())) : null;
                nextCursor = anyBeyond(filter, query.ascending(), afterRow(rows.getLast()));
            }
        }

        TestLabels labels = forms.labels(department.id());
        Map<UUID, String> accessionNumbers =
                samples.accessionNumbers(rows.stream().map(Result::getSampleId).toList());
        List<ResultResponse> items = rows.stream()
                .map(result -> response(result, department.code(), accessionNumbers, labels))
                .toList();
        return new ResultPageResponse(items, query.size(), totalItems, nextCursor, previousCursor);
    }

    /**
     * Keyset paging (plan M1.10) with Spring Data's scrolling API: at most {@code limit} rows of {@code filter} after or
     * before the cursor's {@code (receivedAt, id)} in the list's order (received time, then id; oldest or newest
     * first), returned in that order. Spring Data adds the keyset
     * predicate ({@code receivedAt < t or (receivedAt = t and id < id)} for "after" newest first, mirrored for the other
     * cases), reads {@code limit + 1} rows to tell whether there are more, and for "before" reads in the reverse order
     * and turns the rows back. The cursor is only a position: {@code filter} (department, test, status, range) and the
     * Hibernate department filter apply as on any page.
     *
     * <p>The extra bound {@code receivedAt <= t} (or {@code >= t}) changes no row: it is implied by the keyset
     * predicate, which PostgreSQL cannot turn into an index range by itself. With it, the page is one range read of
     * {@code result_department_received_at_id_idx} (V34) starting at the cursor, at any depth.
     */
    private Window<Result> scroll(Specification<Result> filter, boolean ascending, KeysetCursor cursor, int limit) {
        Sort order = Sort.by(ascending ? Sort.Direction.ASC : Sort.Direction.DESC, "receivedAt", "id");
        boolean forward = cursor.direction() == KeysetCursor.Direction.AFTER;
        // Rows read lie at or before the cursor's time when reading forward newest first, or backward oldest first.
        Specification<Result> bound = forward != ascending
                ? (root, criteria, builder) -> builder.lessThanOrEqualTo(root.get("receivedAt"), cursor.at())
                : (root, criteria, builder) -> builder.greaterThanOrEqualTo(root.get("receivedAt"), cursor.at());
        Map<String, Object> keys = Map.of("receivedAt", cursor.at(), "id", cursor.id());
        ScrollPosition position = forward ? ScrollPosition.forward(keys) : ScrollPosition.backward(keys);
        return results.findBy(
                filter.and(bound), query -> query.sortBy(order).limit(limit).scroll(position));
    }

    /**
     * {@code cursor}'s text if at least one row of {@code filter} lies beyond it in its direction, else null; null
     * also for no cursor (a boundary row outside the cursor's years).
     */
    private String anyBeyond(Specification<Result> filter, boolean ascending, KeysetCursor cursor) {
        if (cursor == null) {
            return null;
        }
        return scroll(filter, ascending, cursor, 1).isEmpty() ? null : cursor.encode();
    }

    /**
     * The position after {@code result}: the next page starts with the row that follows it. Null for a row received
     * outside the years a cursor holds (M1-U4 privacy review, note 1; see {@link KeysetCursor#holds}: written by SQL,
     * or registered with a supplied accession number before M1-U5 bounded the received time to 2000 or later), so its
     * page is answered without a cursor on that side, never a 500.
     */
    private static KeysetCursor afterRow(Result result) {
        return KeysetCursor.holds(result.getReceivedAt())
                ? KeysetCursor.after(result.getReceivedAt(), result.getId())
                : null;
    }

    /** The position before {@code result}: the previous page ends with the row that precedes it; null as above. */
    private static KeysetCursor beforeRow(Result result) {
        return KeysetCursor.holds(result.getReceivedAt())
                ? KeysetCursor.before(result.getReceivedAt(), result.getId())
                : null;
    }

    /** The cursor's text; null for no cursor. */
    private static String text(KeysetCursor cursor) {
        return cursor == null ? null : cursor.encode();
    }

    /**
     * One result, if the caller may read results in its department. A result of a department where the caller may not
     * read results (a Viewer's, dashboards only) answers the same 404 as an unknown id (privacy review of unit M3-U2,
     * P1); the {@code requireDepartment} behind the filter stays as a second line.
     */
    @Transactional(readOnly = true)
    public ResultResponse get(String id) {
        AccessContext access = AccessContextHolder.require();
        Result result = parseId(id)
                .flatMap(results::findById)
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.RESULT_READ))
                .orElseThrow(() -> Problems.notFound(RESULT_NOT_FOUND));
        access.requireDepartment(result.getDepartmentId(), Permission.RESULT_READ);
        String departmentCode = directory.findAll().stream()
                .filter(department -> department.id().equals(result.getDepartmentId()))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A result of an unknown department."));
        return response(
                result,
                departmentCode,
                samples.accessionNumbers(List.of(result.getSampleId())),
                forms.labels(result.getDepartmentId()));
    }

    /**
     * A department the caller can see, with {@code RESULT_READ} there.
     *
     * @throws ErrorResponseException 404 for a department that is not visible or does not exist (same body), except a
     *     restricted department withheld from the caller's all-departments grant, which is 403 (S3b.1)
     * @throws AccessDeniedException 403 for a visible department without {@code RESULT_READ}
     */
    private Department readableDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        Department department = directory.findAll().stream()
                .filter(candidate -> candidate.code().equals(code))
                .filter(candidate -> access.knowsDepartment(candidate.id()))
                .findFirst()
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        access.requireDepartment(department.id(), Permission.RESULT_READ);
        return department;
    }

    private static ResultResponse response(
            Result result, String departmentCode, Map<UUID, String> accessionNumbers, TestLabels labels) {
        TestLabel label = labels.tests().get(result.getTestDefinitionId());
        Integer version = labels.formVersions().get(result.getFormSchemaId());
        String accessionNo = accessionNumbers.get(result.getSampleId());
        if (label == null || version == null || accessionNo == null) {
            throw new IllegalStateException("A result whose test, form or sample is not visible.");
        }
        return response(result, departmentCode, accessionNo, label, version);
    }

    private static ResultResponse response(
            Result result, String departmentCode, String accessionNo, TestLabel label, int version) {
        return new ResultResponse(
                result.getId(),
                departmentCode,
                accessionNo,
                label.code(),
                label.name(),
                label.numeric() ? "numeric" : "qualitative",
                label.unit(),
                version,
                result.getValueNumeric(),
                result.getValueText(),
                result.getInterpretation(),
                List.of(FlagColumns.toColumn(result.getFlags())),
                result.getAttributes(),
                result.getStatus().name(),
                result.getReceivedAt(),
                result.getEnteredAt(),
                result.getReleasedAt(),
                result.getRecordedEventId());
    }

    /**
     * {@code attributes} plus the error's JSON Pointer, with a fixed message per keyword. Nested fields keep their path
     * (e.g. {@code attributes/isolates/0/phenotypes}, S3b.4). An unknown member ({@code additionalProperties}, whose
     * pointer is the submitted name) is reported on the object that holds it ({@code attributes} itself at the top),
     * and a pointer naming anything other than form fields and array positions on {@code attributes}, so a submitted
     * key is never echoed.
     */
    private static FieldError fieldError(AttributeError error) {
        String candidate = error.keyword().equals("additionalProperties") ? error.location() : error.pointer();
        String pointer = candidate != null && PLAIN_POINTER.matcher(candidate).matches() ? candidate : "";
        String field = pointer.isEmpty() ? "attributes" : "attributes" + pointer;
        String message = switch (error.keyword()) {
            case "required" -> "is required";
            case "additionalProperties" -> "contains a field that is not part of this form";
            case "type" -> "has the wrong type";
            case "minimum", "exclusiveMinimum" -> "is below the lowest plausible value";
            case "maximum", "exclusiveMaximum" -> "is above the highest plausible value";
            case "enum", "const" -> "is not one of the allowed values";
            case "maxLength" -> "is too long";
            case "minLength" -> "is too short";
            case "pattern" -> "has the wrong format";
            case "false" -> "must be left empty for this result";
            case "multipleOf" -> "has too many decimal places";
            case "uniqueItems" -> "lists the same value more than once";
            case "maxItems" -> "has too many entries";
            case "minItems" -> "needs at least one entry";
            default -> "is not valid";
        };
        return new FieldError(field, message);
    }

    private static Optional<UUID> parseId(String id) {
        if (id == null || id.length() != 36) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
