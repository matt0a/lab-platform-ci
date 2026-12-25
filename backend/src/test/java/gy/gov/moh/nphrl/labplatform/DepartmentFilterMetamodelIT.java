package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import java.util.TreeMap;
import org.hibernate.annotations.Filter;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * The same check as {@link DepartmentFilterMappingTest}, from Hibernate's runtime metamodel instead of
 * annotations: every mapped entity attribute whose column is {@code department_id} (whatever the Java name or
 * mapping style) belongs to a filtered entity or a documented exception, and is the {@code departmentId}
 * attribute.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class DepartmentFilterMetamodelIT {

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void everyDepartmentIdColumnInTheMetamodelIsCovered() {
        Map<String, String> attributeByEntity = new TreeMap<>();
        Map<String, Boolean> filteredByEntity = new TreeMap<>();
        entityManagerFactory
                .unwrap(SessionFactoryImplementor.class)
                .getMappingMetamodel()
                .forEachEntityDescriptor(persister -> persister.forEachAttributeMapping(attribute ->
                        attribute.forEachSelectable((index, selectable) -> {
                            if ("department_id".equalsIgnoreCase(selectable.getSelectionExpression())) {
                                Class<?> type = persister.getMappedClass();
                                attributeByEntity.put(type.getSimpleName(), attribute.getAttributeName());
                                filteredByEntity.put(type.getSimpleName(), hasDepartmentFilter(type));
                            }
                        })));

        assertThat(attributeByEntity.keySet())
                .containsExactlyInAnyOrderElementsOf(DepartmentFilterMappingTest.expectedWithDepartment());
        assertThat(attributeByEntity.values()).containsOnly("departmentId");
        filteredByEntity.forEach((entity, filtered) -> assertThat(filtered)
                .as("%s carries the department filter", entity)
                .isEqualTo(DepartmentFilterMappingTest.FILTERED.containsKey(entity)));
    }

    private static boolean hasDepartmentFilter(Class<?> type) {
        for (Filter filter : type.getAnnotationsByType(Filter.class)) {
            if (filter.name().equals(DepartmentFilter.NAME)) {
                return true;
            }
        }
        return false;
    }
}
