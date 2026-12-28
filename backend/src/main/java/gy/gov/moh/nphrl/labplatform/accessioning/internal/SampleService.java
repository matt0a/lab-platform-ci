package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.accessioning.internal.SampleResponse.SampleFacility;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory.Department;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.Constraints;
import gy.gov.moh.nphrl.labplatform.shared.EntryTransactions;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Sample registration and lookup by accession number or internal id (plan §2.4, steps S1.8 and S1.13b).
 *
 * <ul>
 *   <li>Registering needs {@code SAMPLE_REGISTER} in the department named in the body; any other department
 *       (another one, or one that does not exist) is 403 with the same fixed body.
 *   <li>The coded patient is created on first use and reused afterwards; a reused code must come with the same
 *       sex, age band and region (409 otherwise, without saying which differs or anything about other samples).
 *   <li>Without a patient code (absent or empty; D40 demo version, S1.13b) a new patient is created with a generated
 *       code ({@link PatientCodeGenerator}), in this transaction under the operation lock, and the response carries
 *       it, so a replay returns the same code. A generated code that is taken is retried, at most
 *       {@link #PATIENT_CODE_ATTEMPTS} times, then the save is refused with a fixed 409 and nothing is written.
 *       Generated codes are never logged.
 *   <li>Accession numbers are unique across the laboratory. A duplicate is 409 with one fixed body, whichever
 *       department holds the number, so the answer never reveals another department's sample. Without a number,
 *       one is generated for the Guyana day the sample was received, skipping numbers already taken.
 *   <li>The facility that sent the sample (S3b.2) is sent as a facility code. A department whose config has
 *       {@code facilityRequired} (Microbiology) needs one: missing is a 400 field error. Elsewhere it is optional.
 *       Any code sent must name an active facility; an unknown or inactive one is a 400 field error "Choose a
 *       facility from the list". A sample keeps its facility, and shows it, after the facility is deactivated.
 *   <li>Reading a sample (by accession number or by id) needs {@code RESULT_READ} in its department; a sample of a
 *       department where the caller lacks {@code RESULT_READ} (it cannot see the department, or sees it as a Viewer
 *       does) is 404 exactly like an unknown one.
 * </ul>
 *
 * Every refusal happens before anything is written, or rolls the transaction back. Every lock wait of a registration
 * is bounded (S2.13): a wait beyond {@code labplatform.entry.lock-timeout} is 503 {@code record-busy}.
 */
@Service
class SampleService {

    static final String NOT_PERMITTED = "Not permitted in this department.";
    static final String SAMPLE_NOT_FOUND = "Sample not found.";
    static final String DUPLICATE_TITLE = "Accession number already registered";
    static final String DUPLICATE_DETAIL =
            "This accession number is already registered. Check the number, or leave it empty to have one generated.";
    static final String PATIENT_MISMATCH_TITLE = "Patient details do not match";
    static final String PATIENT_MISMATCH_DETAIL = "This patient code is already registered with a different sex, age"
            + " band or region. Check the patient code and details.";
    static final String CODE_NOT_CREATED_TITLE = "Patient code not created";
    static final String CODE_NOT_CREATED_DETAIL =
            "A new patient code could not be created. Save the sample again to try another code.";

    /** Generated codes tried before giving up (31^6 codes, so even one collision is rare). */
    static final int PATIENT_CODE_ATTEMPTS = 10;

    static final String DAY_FULL_TITLE = "No accession numbers left";
    static final String DAY_FULL_DETAIL =
            "All accession numbers for that day are used. Enter the accession number from the sample label.";

    static final String FACILITY_FIELD = "facilityCode";
    static final String FACILITY_MISSING = "is required";
    static final String FACILITY_NOT_LISTED = "Choose a facility from the list";

    /** Counter of refused registrations; its only tag is {@code outcome}. */
    static final String REFUSALS_METRIC = "labplatform.sample.registration.refusals";

    private static final Logger log = LoggerFactory.getLogger(SampleService.class);

    /** Clock skew tolerated between the client and the server for "received now". */
    static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(5);

    /**
     * Earliest received time: the first instant of 2000 in Guyana (M1-U4 privacy review, note 1). Accession numbers
     * have days in 2000-2099 and the QC run time starts in 2000 too; without it a supplied accession number let any
     * time through, years before 1 included, which no keyset cursor of the results list can hold. Collected times are
     * only checked against the received time, as before.
     */
    static final Instant EARLIEST_RECEIVED =
            LocalDate.of(2000, 1, 1).atStartOfDay(AccessionNumbers.GUYANA).toInstant();

    static final String EARLIEST_RECEIVED_MESSAGE = "must be in 2000 or later";

    private final DepartmentDirectory directory;
    private final SampleRepository samples;
    private final PatientRepository patients;
    private final AccessioningSql sql;
    private final ApplicationEventPublisher events;
    private final IdempotentCreates idempotentCreates;
    private final PatientCodeGenerator patientCodes;
    private final EntryTransactions entryTransactions;
    private final Facilities facilities;
    private final Counter patientMismatches;
    private final Clock clock = Clock.systemUTC();

    SampleService(
            DepartmentDirectory directory,
            SampleRepository samples,
            PatientRepository patients,
            AccessioningSql sql,
            ApplicationEventPublisher events,
            IdempotentCreates idempotentCreates,
            PatientCodeGenerator patientCodes,
            EntryTransactions entryTransactions,
            Facilities facilities,
            MeterRegistry meters) {
        this.directory = directory;
        this.samples = samples;
        this.patients = patients;
        this.sql = sql;
        this.events = events;
        this.idempotentCreates = idempotentCreates;
        this.patientCodes = patientCodes;
        this.entryTransactions = entryTransactions;
        this.facilities = facilities;
        this.patientMismatches = Counter.builder(REFUSALS_METRIC)
                .description("Sample registrations refused, by reason (no other tags: never codes or users)")
                .tag("outcome", "patient-details-mismatch")
                .register(meters);
    }

    /**
     * The department named {@code code} if the caller holds {@code SAMPLE_REGISTER} there.
     *
     * @throws AccessDeniedException (403) for any other department, existing or not
     */
    @Transactional(readOnly = true)
    public Department registeringDepartment(String code) {
        AccessContext access = AccessContextHolder.require();
        return directory.findAll().stream()
                .filter(department -> department.code().equals(code))
                .filter(department -> access.hasPermission(department.id(), Permission.SAMPLE_REGISTER))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
    }

    /**
     * Registers a sample at most once per idempotency key (S1.8b): a retry with the same key gets the stored
     * response; see {@link IdempotentCreates} and the class description for the rules.
     *
     * <p>One transaction with every lock wait bounded by {@code labplatform.entry.lock-timeout} ({@link
     * EntryTransactions}, S2.13): the operation row, the idempotency claim, the per-day accession lock and the
     * patient insert all wait at most the limit; a wait that hits it rolls everything back and is answered 503
     * {@code record-busy}.
     */
    public IdempotentCreates.Created<SampleResponse> register(
            IdempotentCreates.Request idempotency, RegisterSampleRequest request) {
        return entryTransactions.run(() -> idempotentCreates.create(
                idempotency,
                OperationKind.SAMPLE,
                () -> registeringDepartment(request.department()).id(),
                () -> registerOnce(request),
                SampleResponse.class,
                SampleResponse::id));
    }

    private SampleResponse registerOnce(RegisterSampleRequest request) {
        AccessContext access = AccessContextHolder.require();
        UUID actor = access.userId().orElseThrow(() -> new AccessDeniedException(NOT_PERMITTED));
        Department department = registeringDepartment(request.department());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<FieldError> errors = new ArrayList<>(timeErrors(request, now));
        Optional<Facility> facility = facility(department, request.facilityCode(), errors);
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }

        String accessionNo = request.accessionNo() == null
                ? generateAccessionNumber(AccessionNumbers.guyanaDay(request.receivedAt()))
                : checkedSuppliedAccessionNumber(request.accessionNo());

        Sex sex = Sex.valueOf(request.sex());
        AgeBand ageBand = AgeBand.fromCode(request.ageBand());
        boolean newCode = request.patientCode() == null || request.patientCode().isEmpty();
        String patientCode = newCode ? newPatient(sex, ageBand, request.region(), now) : request.patientCode();
        boolean patientCreated = newCode || sql.insertPatientIfAbsent(patientCode, sex, ageBand, request.region(), now);
        Patient patient = patients.findByPatientCode(patientCode)
                .orElseThrow(() -> new IllegalStateException("The coded patient was not stored."));
        if (patient.getSex() != sex || patient.getAgeBand() != ageBand || patient.getRegion() != request.region()) {
            // Repeated mismatches could be someone probing a shared patient's details: visible in the log (user id
            // only, never the code or the details) and as a metric.
            log.info(
                    "Sample registration refused: patient details do not match the registered patient (user {}).",
                    actor);
            patientMismatches.increment();
            throw Problems.conflict(PATIENT_MISMATCH_TITLE, PATIENT_MISMATCH_DETAIL);
        }

        Priority priority = request.priority() == null ? Priority.ROUTINE : Priority.valueOf(request.priority());
        Sample sample;
        try {
            sample = samples.saveAndFlush(new Sample(
                    accessionNo,
                    patient.getId(),
                    department.id(),
                    request.collectedAt() == null ? null : request.collectedAt().truncatedTo(ChronoUnit.MICROS),
                    request.receivedAt().truncatedTo(ChronoUnit.MICROS),
                    priority,
                    facility.map(Facility::id).orElse(null),
                    now));
        } catch (DataIntegrityViolationException failure) {
            if (Constraints.violated(failure, "sample_accession_no_key")) {
                // A concurrent registration took the number between the check and the insert.
                throw duplicateAccessionNumber();
            }
            throw failure;
        }
        events.publishEvent(new SampleRegistered(
                UuidV7.next(),
                sample.getId(),
                department.id(),
                patient.getId(),
                patientCreated,
                priority.name(),
                sample.getReceivedAt(),
                actor,
                now));
        return SampleResponse.of(
                sample,
                patient,
                department.code(),
                facility.map(SampleService::view).orElse(null));
    }

    /**
     * The active facility named by {@code code}; empty when none is sent (adding a field error if the department
     * requires one) or when the code names no active facility (adding "Choose a facility from the list").
     */
    private Optional<Facility> facility(Department department, String code, List<FieldError> errors) {
        if (code == null || code.isEmpty()) {
            if (facilities.requiredFor(department.code())) {
                errors.add(new FieldError(FACILITY_FIELD, FACILITY_MISSING));
            }
            return Optional.empty();
        }
        Optional<Facility> facility = facilities.findByCode(code).filter(Facility::active);
        if (facility.isEmpty()) {
            errors.add(new FieldError(FACILITY_FIELD, FACILITY_NOT_LISTED));
        }
        return facility;
    }

    private static SampleFacility view(Facility facility) {
        return new SampleFacility(facility.code(), facility.name());
    }

    /**
     * The sample with this accession number (sent in the body of {@code POST /samples/lookup}, never in a path, D37),
     * if the caller may read results in its department.
     *
     * <p>The record is found only where the caller may read results ({@code RESULT_READ} in the sample's department):
     * a department the caller can merely see (a Viewer's, dashboards only) answers the same 404 as an unknown one, so
     * nothing tells whether such a record exists (privacy review of unit M3-U2, P1: accession numbers run in
     * sequence per day). The {@code requireDepartment} behind the filter stays as a second line.
     *
     * <p><b>Every refusal is the same empty result</b> (register item 104, the merge of unit M4-C1b's read auditing
     * with unit M3-U2): a malformed number (the request's own pattern refuses one first, so only a direct call sends
     * one), an unknown number (one of an impossible date included), a sample of a department the caller cannot
     * see and one of a department the caller sees but may not read results in. The controller then records one
     * {@code found:false} row and answers {@link #sampleNotFound()} for all of them, without depending on what was
     * thrown, so unknown and refused take the same audit path.
     *
     * <p><b>A limit, accepted:</b> the refused-but-existing path (a department the caller sees but may not read results
     * in) costs one entity load more than the unknown path; no extra query. The answers are the same; the time to
     * give them may differ by that load.
     *
     * @return the sample, or empty for every refusal
     */
    @Transactional(readOnly = true)
    public Optional<SampleResponse> lookupByAccessionNo(String accessionNo) {
        AccessContext access = AccessContextHolder.require();
        if (!AccessionNumbers.isWellFormed(accessionNo)) {
            return Optional.empty();
        }
        return samples.findByAccessionNo(accessionNo)
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.RESULT_READ))
                .map(found -> readable(found, access));
    }

    /**
     * The sample with this internal id (the {@code resource} of a completed sample operation, S1.13b), if the caller
     * may read results in its department.
     *
     * <p>The same rule as {@link #lookupByAccessionNo}: found only where the caller may read results.
     *
     * @throws ErrorResponseException 404 for an unknown or malformed id or a sample of a department where the caller
     *     may not read results (the same fixed answer)
     */
    @Transactional(readOnly = true)
    public SampleResponse findById(String id) {
        AccessContext access = AccessContextHolder.require();
        Sample sample = parseId(id)
                .flatMap(samples::findById)
                .filter(found -> access.hasPermission(found.getDepartmentId(), Permission.RESULT_READ))
                .orElseThrow(SampleService::sampleNotFound);
        return readable(sample, access);
    }

    private SampleResponse readable(Sample sample, AccessContext access) {
        access.requireDepartment(sample.getDepartmentId(), Permission.RESULT_READ);
        Patient patient = samples.findPatientOfSample(sample.getId())
                .orElseThrow(() -> new IllegalStateException("A sample without its patient."));
        String departmentCode = directory.findAll().stream()
                .filter(department -> department.id().equals(sample.getDepartmentId()))
                .map(Department::code)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A sample of an unknown department."));
        SampleFacility facility = sample.getFacilityId() == null
                ? null
                : facilities
                        .findById(sample.getFacilityId())
                        .map(SampleService::view)
                        .orElseThrow(() -> new IllegalStateException("A sample of an unknown facility."));
        return SampleResponse.of(sample, patient, departmentCode, facility);
    }

    /**
     * Creates a patient with a newly generated code and returns the code: {@code INSERT ... ON CONFLICT DO NOTHING}
     * reports a taken code without failing the transaction, so another code is tried.
     *
     * @throws ErrorResponseException 409 after {@link #PATIENT_CODE_ATTEMPTS} taken codes
     */
    private String newPatient(Sex sex, AgeBand ageBand, int region, Instant now) {
        for (int attempt = 0; attempt < PATIENT_CODE_ATTEMPTS; attempt++) {
            String candidate = patientCodes.next();
            if (sql.insertPatientIfAbsent(candidate, sex, ageBand, region, now)) {
                return candidate;
            }
        }
        throw Problems.conflict(CODE_NOT_CREATED_TITLE, CODE_NOT_CREATED_DETAIL);
    }

    private static List<FieldError> timeErrors(RegisterSampleRequest request, Instant now) {
        List<FieldError> errors = new ArrayList<>();
        if (request.receivedAt().isAfter(now.plus(FUTURE_TOLERANCE))) {
            errors.add(new FieldError("receivedAt", "must not be in the future"));
        }
        if (request.receivedAt().isBefore(EARLIEST_RECEIVED)) {
            errors.add(new FieldError("receivedAt", EARLIEST_RECEIVED_MESSAGE));
        }
        if (request.collectedAt() != null && request.collectedAt().isAfter(request.receivedAt())) {
            errors.add(new FieldError("collectedAt", "must not be after the time the sample was received"));
        }
        return errors;
    }

    private String checkedSuppliedAccessionNumber(String accessionNo) {
        Optional<LocalDate> day = AccessionNumbers.dayOf(accessionNo);
        if (day.isEmpty()) {
            throw Problems.invalid("accessionNo", "must contain a real date as YYMMDD");
        }
        int sequence = AccessionNumbers.sequenceOf(accessionNo).orElse(0);
        if (sequence < 1) {
            throw Problems.invalid("accessionNo", "must end in a sequence number from 0001 to 9999");
        }
        // Serialise with every other registration of the same day (supplied or generated) before the check, so a
        // racing duplicate is refused here and never reaches the unique index.
        sql.lockDay(day.get());
        if (sql.accessionNumberTaken(accessionNo)) {
            throw duplicateAccessionNumber();
        }
        return accessionNo;
    }

    private String generateAccessionNumber(LocalDate day) {
        if (day.getYear() < 2000 || day.getYear() > 2099) {
            throw Problems.invalid("receivedAt", "must be a date in 2000-2099");
        }
        while (true) {
            int sequence = sql.nextSequence(day);
            if (sequence > AccessionNumbers.MAX_SEQUENCE) {
                throw Problems.conflict(DAY_FULL_TITLE, DAY_FULL_DETAIL);
            }
            String candidate = AccessionNumbers.format(day, sequence);
            if (!sql.accessionNumberTaken(candidate)) {
                return candidate;
            }
        }
    }

    /**
     * The fixed 404 (its {@code instance} is the application's path-free one); also the lookup's answer to every
     * refusal ({@code SampleController.lookupSample}).
     */
    static ErrorResponseException sampleNotFound() {
        return Problems.notFound(SAMPLE_NOT_FOUND);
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

    private static ErrorResponseException duplicateAccessionNumber() {
        return Problems.conflict(DUPLICATE_TITLE, DUPLICATE_DETAIL);
    }
}
