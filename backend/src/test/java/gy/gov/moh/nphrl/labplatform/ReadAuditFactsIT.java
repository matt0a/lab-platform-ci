package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatformtest.readaudit.IdentifierFixtures;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rule 1's audit-fact check (main-application plan, section 5d, part (c), rule 1, "give audit facts that match what it
 * serves"; step M4.6): for every main-code record implementing {@code AuditedRecord}, one instance built with a distinct
 * marker in each component is written with the APPLICATION CONTEXT's {@link JsonMapper}, and
 * {@code auditedEntityId()} must equal the written {@code id} and {@code auditedDepartmentCode()} the written
 * {@code department} (or the properties {@code ReadAuditArchitectureTest.AUDIT_FACT_COMPONENTS} names for the record).
 * It compares with what Jackson writes, not with the markers passed in, so an overridden accessor is caught. It needs
 * the context's mapper, so it is an integration test beside {@code ReadAuditMapperModulesIT}; the rest of rule 1 is in
 * {@code ReadAuditArchitectureTest}.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReadAuditFactsIT {

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void everyAuditedRecordOfMainCodeStatesTheFactsItServes() {
        JavaClasses production = ReadAuditArchitectureTest.PRODUCTION;

        assertThat(ReadAuditArchitectureTest.auditedRecords(production))
                .as("the rule reads today's two identified answers")
                .contains(
                        "gy.gov.moh.nphrl.labplatform.accessioning.internal.SampleResponse",
                        "gy.gov.moh.nphrl.labplatform.results.internal.ResultResponse");
        assertThat(factFindings(production)).isEmpty();
        assertThat(ReadAuditArchitectureTest.AUDIT_FACT_COMPONENTS.values())
                .allSatisfy(facts -> assertThat(facts.reason()).isNotBlank());
    }

    static Stream<Arguments> plantedFacts() {
        return Stream.of(
                Arguments.of(IdentifierFixtures.WrongEntityId.class, "auditedEntityId()"),
                Arguments.of(IdentifierFixtures.OverriddenIdAccessor.class, "auditedEntityId()"),
                Arguments.of(IdentifierFixtures.FixedDepartment.class, "auditedDepartmentCode()"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("plantedFacts")
    void aRecordWhoseFactsDifferFromWhatItServesIsRefused(Class<?> fixture, String expected) throws Exception {
        assertThat(findingsFor(fixture)).anyMatch(finding -> finding.contains(expected));
    }

    @Test
    void theAcceptedFixtureStatesItsFacts() throws Exception {
        assertThat(findingsFor(ReadAuditFixtures.Identified.class)).isEmpty();
    }

    /**
     * What the context's mapper writes for a record whose component is renamed only on its canonical constructor's
     * parameter (code review, round 2, suggestion 1): the fact the naming net's reading of that parameter rests on.
     */
    @Test
    void aRenameOnTheCanonicalConstructorParameterIsWhatTheMapperWrites() {
        JsonNode written = jsonMapper.valueToTree(new IdentifierFixtures.WrittenByItsConstructor("planted"));

        assertThat(written.properties()).extracting(Map.Entry::getKey).containsExactly("accessionNo");
    }

    private List<String> factFindings(JavaClasses classes) {
        List<String> findings = new ArrayList<>();
        for (String record : ReadAuditArchitectureTest.auditedRecords(classes)) {
            try {
                findings.addAll(findingsFor(classes.get(record).reflect()));
            } catch (ReflectiveOperationException | RuntimeException | AssertionError unbuildable) {
                findings.add(record + " : cannot be built with markers (" + unbuildable.getMessage() + ")");
            }
        }
        return findings;
    }

    private List<String> findingsFor(Class<?> record) throws ReflectiveOperationException {
        ReadAuditArchitectureTest.AuditFacts facts = ReadAuditArchitectureTest.AUDIT_FACT_COMPONENTS.getOrDefault(
                record.getName(), new ReadAuditArchitectureTest.AuditFacts("id", "department", "the default names"));
        ReadAuditArchitectureTest.Marked marked = ReadAuditArchitectureTest.marked(record);
        AuditedRecord audited = (AuditedRecord) marked.instance();
        JsonNode written = jsonMapper.valueToTree(audited);
        List<String> findings = new ArrayList<>();
        for (Map.Entry<String, String> fact : Map.of(
                        facts.idProperty(),
                        String.valueOf(audited.auditedEntityId()),
                        facts.departmentProperty(),
                        String.valueOf(audited.auditedDepartmentCode()))
                .entrySet()) {
            JsonNode value = written.get(fact.getKey());
            String name = fact.getKey().equals(facts.idProperty()) ? "auditedEntityId()" : "auditedDepartmentCode()";
            if (value == null || !value.isString()) {
                findings.add(record.getName() + " : writes no text property " + fact.getKey() + " for " + name);
            } else if (!value.asString().equals(fact.getValue())) {
                findings.add(record.getName() + " : " + name + " is not the written " + fact.getKey());
            }
        }
        return findings;
    }
}
