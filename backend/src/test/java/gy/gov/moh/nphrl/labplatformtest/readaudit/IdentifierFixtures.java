package gy.gov.moh.nphrl.labplatformtest.readaudit;

import com.fasterxml.jackson.annotation.JsonProperty;
import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.PatientIdentifier;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures.Identified;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.util.ReflectionUtils;
import tools.jackson.databind.JsonNode;

/**
 * Planted classes for rules 1 and 4 of {@code ReadAuditArchitectureTest} and for {@code ReadAuditFactsIT}
 * (main-application plan, section 5d, part (c); step M4.6). Each must be refused for the reason its name gives, except
 * the accepted controls. Never instantiated by the application and never in a context; a {@code @TestConfiguration}
 * holder for the same reason as {@link ReadAuditFixtures}.
 *
 * <p>The constructor call to {@code Audited} outside {@code ReadAudit} cannot be written here (the constructor is
 * package-private): it is {@code identity.PlantedAuditedConstruction}, in the test sources of {@code identity}'s
 * package.
 */
@TestConfiguration(proxyBeanMethods = false)
public class IdentifierFixtures {

    private IdentifierFixtures() {}

    // ==== Rule 1 ====

    /** The naming net: a component named like an identifier, without {@code @PatientIdentifier}. */
    public record PlantedRow(String accessionNo) {}

    /** The net reads the written name too: a component written as {@code patient_code}, without the annotation. */
    public record WrittenAsPatientCode(
            @JsonProperty("patient_code") String code) {}

    /** The net reads an explicit accessor's {@code @JsonProperty} too (code review, round 1, suggestion 8). */
    public record WrittenByItsAccessor(String ref) {
        @Override
        @JsonProperty("accessionNo")
        public String ref() {
            return ref;
        }

        @Override
        public String toString() {
            return "WrittenByItsAccessor[]";
        }
    }

    /**
     * The net reads a canonical constructor parameter's {@code @JsonProperty} too (code review, round 2, suggestion 1);
     * what the context's mapper writes for it is pinned by {@code ReadAuditFactsIT}.
     */
    public record WrittenByItsConstructor(String ref) {
        public WrittenByItsConstructor(@JsonProperty("accessionNo") String ref) {
            this.ref = ref;
        }

        @Override
        public String toString() {
            return "WrittenByItsConstructor[]";
        }
    }

    /**
     * A {@code @JsonProperty} on a parameter of a NON-canonical constructor (no {@code @JsonCreator}): refused by rule 2
     * as any other place (round 2 batch confirm, suggestion 1); only the canonical constructor's parameters are the
     * components.
     */
    public record RenamedByAnotherConstructor(String ref, int count) {
        public RenamedByAnotherConstructor(@JsonProperty("planted") String ref) {
            this(ref, 0);
        }
    }

    /** A page whose {@code auditedItems()} returns a fresh empty list, not its own (code review, suggestion 3). */
    public record EmptyItemsPage(List<Identified> items) implements AuditedPage<Identified> {
        public EmptyItemsPage {
            items = List.copyOf(items);
        }

        @Override
        public List<Identified> auditedItems() {
            return List.of();
        }
    }

    /** An identified record that does not implement {@code AuditedRecord}. */
    public record NotAnAuditedRecord(
            UUID id, @PatientIdentifier String accessionNo, String department) {
        @Override
        public String toString() {
            return "NotAnAuditedRecord[" + id + "]";
        }
    }

    /** An identified record with the generated {@code toString()}, which prints the accession number. */
    public record GeneratedToString(
            UUID id, @PatientIdentifier String accessionNo, String department) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.SAMPLE;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }
    }

    /** {@code auditedEntityId()} returns another {@code UUID} component than the written {@code id}. */
    public record WrongEntityId(
            UUID id, UUID eventId, @PatientIdentifier String accessionNo, String department) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return eventId;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.RESULT;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }

        @Override
        public String toString() {
            return "WrongEntityId[" + id + "]";
        }
    }

    /** The accessor {@code id()} returns another component, while {@code auditedEntityId()} returns the field. */
    public record OverriddenIdAccessor(
            UUID id, UUID eventId, @PatientIdentifier String accessionNo, String department) implements AuditedRecord {
        @Override
        public UUID id() {
            return eventId;
        }

        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.RESULT;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }

        @Override
        public String toString() {
            return "OverriddenIdAccessor[" + id + "]";
        }
    }

    /** {@code auditedDepartmentCode()} returns a fixed code, not the written {@code department}. */
    public record FixedDepartment(
            UUID id, @PatientIdentifier String accessionNo, String department) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.RESULT;
        }

        @Override
        public String auditedDepartmentCode() {
            return "serology";
        }

        @Override
        public String toString() {
            return "FixedDepartment[" + id + "]";
        }
    }

    /** A page whose {@code auditedItems()} returns a copy, not its own list component. */
    public record CopyingPage(List<Identified> items, String nextCursor) implements AuditedPage<Identified> {
        @Override
        public List<Identified> auditedItems() {
            return List.copyOf(items);
        }
    }

    // ==== Rule 1's toString check for net-caught components that are not text (unit S5-U3, privacy note 2) ====

    /** A net-caught JSON object with the generated {@code toString()}, which prints what it holds. */
    public record NetCaughtJson(JsonNode patientDetails) {}

    /** A net-caught list with the generated {@code toString()}. */
    public record NetCaughtList(List<String> patientCodes) {}

    /** A net-caught map with the generated {@code toString()}. */
    public record NetCaughtMap(Map<String, String> accessionNumbers) {}

    /** A net-caught component of a type that cannot carry a marker: the build fails closed. */
    public record NetCaughtOptional(Optional<String> accessionNo) {}

    /** The accepted control: a net-caught list whose {@code toString()} prints nothing of it. */
    public record NetCaughtListHidden(List<String> patientCodes) {
        @Override
        public String toString() {
            return "NetCaughtListHidden[codes=" + patientCodes.size() + "]";
        }
    }

    // ==== Rule 4 ====

    /** A static field holding an {@code Audited}. */
    public static class CachesAnAudited {
        static Audited<Identified> last;
    }

    /** A service method returning an {@code Audited}. */
    public static class ServiceReturningAnAudited {
        public Audited<Identified> find() {
            return null;
        }
    }

    /** A call to {@code setAccessible}. */
    public static class OpensAField {
        void open(Field field) {
            field.setAccessible(true);
        }
    }

    /** A call to {@code ReflectionUtils.accessibleConstructor(Audited.class, …)}. */
    public static class ReachesTheConstructor {
        Object reach() throws NoSuchMethodException {
            return ReflectionUtils.accessibleConstructor(Audited.class, Object.class);
        }
    }

    /** A {@code MethodHandles.privateLookupIn} call. */
    public static class PrivateLookup {
        Object lookup() throws IllegalAccessException {
            return MethodHandles.privateLookupIn(Audited.class, MethodHandles.lookup());
        }
    }

    /** A service that calls {@code ReadAudit.detail}. */
    public static class ServiceCallingDetail {
        private final ReadAudit audit;

        public ServiceCallingDetail(ReadAudit audit) {
            this.audit = audit;
        }

        void read(Identified body) {
            audit.detail(ReadKind.SAMPLE_VIEWED, body);
        }
    }

    /** A class other than {@code ReadAudit} that builds a {@code ReadAudited}, so could publish one. */
    public static class BuildsAReadAudited {
        Object build() {
            return new gy.gov.moh.nphrl.labplatform.identity.ReadAudited(
                    UUID.randomUUID(),
                    java.time.Instant.EPOCH,
                    UUID.randomUUID(),
                    ReadKind.SAMPLE_LOOKED_UP,
                    null,
                    null,
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
    }
}
