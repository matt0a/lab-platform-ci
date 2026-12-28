package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SealedFixtureDepartment;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.identity.internal.IdentityLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The gate with no synthetic profile ({@code test} alone): closed (S5.10a); see {@link ImportGateCase}. With the sealed
 * tier's fixture department in the import catalog ({@link SealedFixtureDepartment}, inserted into this context's own
 * database only), so that its case shows the gate asked after the department checks for a sealed department too.
 */
@SpringBootTest
@Import(SealedFixtureDepartment.InTheImportCatalog.class)
class ImportGateNoSyntheticProfileIT extends ImportGateCase {

    @Autowired
    IdentityLookup identityLookup;

    @Autowired
    AccessContextBuilder accessContexts;

    @Test
    void theUploadIsRefusedBeforeAnythingIsReadOrWritten() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactly("test");
        assertClosed();
    }

    /** E102 New (15): the gate comes after the department checks, so it tells nothing of an unknown department. */
    @Test
    void aDepartmentTheCallerCannotKnowIsStillTheUnknownDepartment() throws Exception {
        long before = loads();

        MvcResult result = uploadTheGlucoseTemplate("no-such-department");

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        JsonNode problem = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(problem.get("detail").asString()).isEqualTo("Department not found.");
        assertThat(loads()).isEqualTo(before);
    }

    /**
     * E93 New (1), E102 New (15), register item 137: with the gate closed, a sealed department the caller is outside
     * (Haematology/Chemistry's Data entry login) is still answered as an unknown code, body for body, not with the
     * gate's 403: the gate is asked after {@code knowsDepartment}.
     */
    @Test
    void aSealedDepartmentIsStillTheUnknownDepartmentWithTheGateClosed() throws Exception {
        SealedFixtureDepartment.insert(jdbc);
        identityLookup.evictAll();
        accessContexts.evictDepartments();
        long before = loads();

        MvcResult sealed = uploadTheGlucoseTemplate(SealedFixtureDepartment.CODE);
        MvcResult unknown = uploadTheGlucoseTemplate("no-such-department");

        assertThat(sealed.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(sealed)).isEqualTo(withoutInstance(unknown));
        assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SealedFixtureDepartment.CODE);
        assertThat(loads()).isEqualTo(before);
    }

    private JsonNode withoutInstance(MvcResult result) throws Exception {
        ObjectNode body = (ObjectNode) jsonMapper.readTree(result.getResponse().getContentAsString());
        body.remove("instance");
        return body;
    }
}
