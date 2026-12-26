package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Reflection scan (plan step S1.6): every JPA entity with a {@code departmentId} field carries the Hibernate
 * {@code departmentFilter}, except the documented exceptions, and the filter definition is fail-closed
 * (auto-enabled, applied to load-by-id, parameters from a resolver that refuses when no scope bound them).
 *
 * <p>Documented exceptions (plan review log, S1.3/S1.4): {@code user_department_role} (identity data; Admin and
 * Director grants have no department, read only through {@code IdentityLookup}) and {@code audit_event}
 * (nullable department, read only with {@code AUDIT_READ}, scoped in its service). {@code patient} has no
 * department at all (shared by design, reached only through a department's own samples).
 */
class DepartmentFilterMappingTest {

    private static final String DEPARTMENT_COLUMN = "department_id";

    private static final String BASE_PACKAGE = "gy.gov.moh.nphrl.labplatform";

    /**
     * Simple class name to table: the department-owned entities of plan §2.3, plus idempotency_record (S1.8b),
     * operation (S1.13b), qc_backfill_progress (S2.3b), qc_corrective_action (S2.6b), result_isolate (S3b.4),
     * result_isolate_susceptibility (S3b.13), interpretation_setting (main-application plan, stage 7, M7.1), ast_test
     * and ast_result (M7.2).
     */
    static final Map<String, String> FILTERED = Map.ofEntries(
            Map.entry("TestDefinition", "test_definition"),
            Map.entry("FormSchema", "form_schema"),
            Map.entry("Sample", "sample"),
            Map.entry("Result", "result"),
            Map.entry("ResultComponent", "result_component"),
            Map.entry("ResultIsolate", "result_isolate"),
            Map.entry("ResultIsolateSusceptibility", "result_isolate_susceptibility"),
            Map.entry("InterpretationSetting", "interpretation_setting"),
            Map.entry("AstTest", "ast_test"),
            Map.entry("AstResult", "ast_result"),
            Map.entry("QcLot", "qc_lot"),
            Map.entry("QcRun", "qc_run"),
            Map.entry("QcMeasurement", "qc_measurement"),
            Map.entry("QcBackfillProgress", "qc_backfill_progress"),
            Map.entry("QcCorrectiveAction", "qc_corrective_action"),
            Map.entry("AlertEvent", "alert_event"),
            Map.entry("Notification", "notification"),
            Map.entry("IdempotencyRecord", "idempotency_record"),
            Map.entry("OperationRecord", "operation"));

    static final Set<String> DOCUMENTED_EXCEPTIONS = Set.of("UserDepartmentRole", "AuditEvent");

    private static final Set<String> NEVER_FILTERED =
            Set.of("Department", "PermissionEntity", "Role", "AppUser", "UserDepartmentRole", "AuditEvent", "Patient");

    @Test
    void everyEntityWithADepartmentIdCarriesTheFilterExceptTheDocumentedExceptions() {
        Map<String, Boolean> withDepartmentId = new TreeMap<>();
        for (Class<?> entity : entities()) {
            if (departmentIdField(entity) != null) {
                withDepartmentId.put(entity.getSimpleName(), departmentFilter(entity) != null);
            }
        }

        Map<String, Boolean> expected = new TreeMap<>();
        FILTERED.keySet().forEach(name -> expected.put(name, true));
        DOCUMENTED_EXCEPTIONS.forEach(name -> expected.put(name, false));
        assertThat(withDepartmentId).isEqualTo(expected);
    }

    static Set<String> expectedWithDepartment() {
        Set<String> names = new java.util.TreeSet<>(FILTERED.keySet());
        names.addAll(DOCUMENTED_EXCEPTIONS);
        return names;
    }

    @Test
    void departmentColumnIsFoundUnderAnyFieldNameAndIsAlwaysCalledDepartmentId() {
        assertThat(departmentIdField(OddlyNamedDepartmentColumn.class))
                .extracting(Field::getName)
                .isEqualTo("owningUnit");

        Map<String, String> fieldNames = new TreeMap<>();
        for (Class<?> entity : entities()) {
            Field field = departmentIdField(entity);
            if (field != null) {
                fieldNames.put(entity.getSimpleName(), field.getName());
            }
        }

        assertThat(fieldNames.keySet()).containsExactlyInAnyOrderElementsOf(expectedWithDepartment());
        // The write guard and the services rely on this name.
        assertThat(fieldNames.values()).containsOnly("departmentId");
    }

    @Test
    void filteredEntitiesUseTheDefaultConditionOnTheirDepartmentIdColumn() {
        for (Class<?> entity : entities()) {
            Filter filter = departmentFilter(entity);
            if (filter == null) {
                continue;
            }
            assertThat(filter.condition())
                    .as("%s overrides the condition", entity)
                    .isEmpty();
            Column column = departmentIdField(entity).getAnnotation(Column.class);
            assertThat(column).as("%s.departmentId column", entity).isNotNull();
            assertThat(column.name()).isEqualTo("department_id");
            assertThat(column.updatable())
                    .as("%s department can change", entity)
                    .isFalse();
        }
    }

    @Test
    void referenceAndIdentityEntitiesAreNeverFiltered() {
        Set<String> filtered = entities().stream()
                .filter(entity -> departmentFilter(entity) != null)
                .map(Class::getSimpleName)
                .collect(Collectors.toSet());

        assertThat(filtered).isEqualTo(FILTERED.keySet()).doesNotContainAnyElementsOf(NEVER_FILTERED);
        assertThat(entities().stream().map(Class::getSimpleName)).containsAll(NEVER_FILTERED);
    }

    @Test
    void filterDefinitionIsFailClosedAndAppliesToLoadById() throws Exception {
        Package identity = Class.forName("gy.gov.moh.nphrl.labplatform.identity.package-info")
                .getPackage();
        FilterDef definition = identity.getAnnotation(FilterDef.class);

        assertThat(definition).isNotNull();
        assertThat(definition.name()).isEqualTo(DepartmentFilter.NAME).isEqualTo("departmentFilter");
        assertThat(definition.defaultCondition().replaceAll("\\s+", " "))
                .isEqualTo("department_id in (:" + DepartmentFilter.PARAMETER + ")");
        assertThat(definition.autoEnabled()).isTrue();
        assertThat(definition.applyToLoadByKey()).isTrue();
        assertThat(definition.parameters()).hasSize(1);
        ParamDef parameter = definition.parameters()[0];
        assertThat(parameter.name()).isEqualTo(DepartmentFilter.PARAMETER);
        assertThat(parameter.resolver()).isEqualTo(DepartmentFilter.FailClosed.class);
    }

    private static Set<Class<?>> entities() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        return scanner.findCandidateComponents(BASE_PACKAGE).stream()
                .map(BeanDefinition::getBeanClassName)
                .map(name -> ClassUtils.resolveClassName(name, DepartmentFilterMappingTest.class.getClassLoader()))
                .collect(Collectors.toSet());
    }

    /**
     * The field holding the department: any field (also inherited) mapped to a {@code department_id} column by
     * {@code @Column} or {@code @JoinColumn}, whatever its name, or a field named {@code departmentId}.
     */
    static Field departmentIdField(Class<?> entity) {
        List<Field> found = new ArrayList<>();
        ReflectionUtils.doWithFields(entity, field -> {
            if (mapsDepartmentIdColumn(field) || field.getName().equals("departmentId")) {
                found.add(field);
            }
        });
        assertThat(found).as("fields of %s mapping department_id", entity).hasSizeLessThanOrEqualTo(1);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static boolean mapsDepartmentIdColumn(Field field) {
        Column column = field.getAnnotation(Column.class);
        JoinColumn joinColumn = field.getAnnotation(JoinColumn.class);
        return (column != null
                        && DEPARTMENT_COLUMN.equalsIgnoreCase(column.name().replace("\"", "")))
                || (joinColumn != null
                        && DEPARTMENT_COLUMN.equalsIgnoreCase(joinColumn.name().replace("\"", "")));
    }

    /** Not an entity (never scanned): proves the scan finds department_id under another field name. */
    @SuppressWarnings("unused")
    static class OddlyNamedDepartmentColumn {
        @Column(name = "DEPARTMENT_ID")
        private UUID owningUnit;
    }

    private static Filter departmentFilter(Class<?> entity) {
        for (Filter filter : entity.getAnnotationsByType(Filter.class)) {
            if (filter.name().equals(DepartmentFilter.NAME)) {
                return filter;
            }
        }
        return null;
    }
}
