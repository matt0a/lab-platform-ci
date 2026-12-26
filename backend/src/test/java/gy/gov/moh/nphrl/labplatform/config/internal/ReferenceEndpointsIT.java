package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.testsupport.ReferenceListReaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two reference read endpoints (main-application plan, stage 6, step M6.9): {@code GET /api/v1/config/organisms}
 * and {@code GET /api/v1/config/ast-cards}, on the isolation tests' shared database, where the startup loader stored the
 * shipped releases and no card release (none ships in stage 6). Every expected value is read from the shipped file by a
 * plain JSON parser or from the database by SQL, never from the code under test.
 *
 * <p>The cards endpoint with a committed card release (the printed order, the release number of a later release, a
 * retired card's {@code active}) is proven in {@code ReferenceReleaseLoaderIT}, which starts on a tree of its own: an
 * exact property set here, with no card release, would say nothing about a card. Synthetic reference data only.
 */
class ReferenceEndpointsIT extends DepartmentIsolationIT {

    private static final String ORGANISMS = "/api/v1/config/organisms";
    private static final String CARDS = "/api/v1/config/ast-cards";

    /**
     * Every seeded login (the Admin, the Director, the lab heads and data entry of each department they hold), and, from
     * register item 177 (a), a holder of the quality assurance role and a login with no department.
     */
    private static final List<String> USERS = List.of(
            ADMIN,
            DIRECTOR,
            HAEM_CHEM_HEAD,
            HAEM_CHEM_ENTRY,
            SEROLOGY_HEAD,
            SEROLOGY_ENTRY,
            "micro.head",
            "micro.entry",
            ReferenceListReaders.QUALITY_ASSURANCE,
            ReferenceListReaders.NO_DEPARTMENT);

    private static final Path SHIPPED_ORGANISMS = Path.of("src/main/resources/config/reference/organisms.json");

    private static final JsonMapper PLAIN = JsonMapper.builder().build();

    @BeforeEach
    void theTwoExtraLoginsExist() {
        ReferenceListReaders.ensure(jdbc, SEED_PASSWORD);
    }

    @Test
    void everyRoleGets200AndAnonymousGets401() throws Exception {
        for (String path : List.of(ORGANISMS, CARDS)) {
            for (String user : USERS) {
                MvcResult result = getAs(user, path);
                assertThat(result.getResponse().getStatus())
                        .as("%s %s", user, path)
                        .isEqualTo(200);
                assertThat(result.getResponse().getContentType())
                        .as("%s %s", user, path)
                        .startsWith("application/json");
            }
            MvcResult anonymous = mockMvc.perform(get(path)).andReturn();
            assertThat(anonymous.getResponse().getStatus()).as(path).isEqualTo(401);
            assertThat(anonymous.getResponse().getContentType()).as(path).startsWith("application/problem+json");
            assertThat(anonymous.getResponse().getContentAsString())
                    .as("nothing of the list before the token is checked")
                    .doesNotContain("ESCHERICHIA_COLI")
                    .doesNotContain("\"organisms\"");
        }
    }

    /**
     * The organisms in the release's order (the shipped file's order, which is not the codes' order), each as the file
     * gives it, group and caption included; the release number and {@code confirmed} are the file's header's.
     */
    @Test
    void organismsComeInTheReleasesOrderWithTheReleaseNumberAndConfirmed() throws Exception {
        JsonNode file = PLAIN.readTree(Files.readString(SHIPPED_ORGANISMS));
        JsonNode body = json(getAs(SEROLOGY_ENTRY, ORGANISMS));

        List<String> fileOrder = new ArrayList<>();
        file.get("organisms")
                .forEach(organism -> fileOrder.add(organism.get("code").asString()));
        assertThat(fileOrder)
                .as("the file's order is not the codes' order, so a sort by code would show")
                .isNotEqualTo(fileOrder.stream().sorted().toList());
        List<String> answered = new ArrayList<>();
        body.get("organisms")
                .forEach(organism -> answered.add(organism.get("code").asString()));
        assertThat(answered).containsExactlyElementsOf(fileOrder);

        assertThat(body.get("release").isInt()).isTrue();
        assertThat(body.get("release").intValue())
                .isEqualTo(file.at("/x-release/number").intValue())
                .isEqualTo(jdbc.sql("SELECT max(release) FROM reference_release WHERE kind = 'ORGANISMS'")
                        .query(Integer.class)
                        .single());
        assertThat(body.get("confirmed").isBoolean()).isTrue();
        assertThat(body.get("confirmed").booleanValue())
                .isEqualTo(file.at("/x-release/confirmed").booleanValue());

        for (int i = 0; i < fileOrder.size(); i++) {
            JsonNode expected = file.get("organisms").get(i);
            JsonNode organism = body.get("organisms").get(i);
            String code = expected.get("code").asString();
            assertThat(organism.get("name").asString())
                    .as(code)
                    .isEqualTo(expected.get("name").asString());
            assertThat(organism.get("kind").asString())
                    .as(code)
                    .isEqualTo(expected.get("kind").asString());
            assertThat(organism.get("gram").asString())
                    .as(code)
                    .isEqualTo(expected.get("gram").asString());
            assertThat(organism.get("active").booleanValue())
                    .as(code)
                    .isEqualTo(expected.get("active").booleanValue());
            assertThat(organism.get("replacedBy")).as(code).isEqualTo(expected.get("replacedBy"));
            JsonNode group = organism.get("group");
            String groupCode = expected.get("groupCode").asString();
            assertThat(group.get("code").asString()).as(code).isEqualTo(groupCode);
            JsonNode fileGroup = groupOf(file, groupCode);
            assertThat(group.get("active").booleanValue())
                    .as(code)
                    .isEqualTo(fileGroup.get("active").booleanValue());
            assertThat(group.get("labelParts"))
                    .as("%s: the caption's runs, italics stated", code)
                    .isEqualTo(fileGroup.get("label"));
        }
    }

    @Test
    void theCardsAnswerWithNoCardReleaseIsTheEmptyBody() throws Exception {
        assertThat(jdbc.sql("SELECT count(*) FROM reference_release WHERE kind = 'CARDS'")
                        .query(Long.class)
                        .single())
                .as("no card release ships in stage 6")
                .isZero();

        JsonNode body = json(getAs(HAEM_CHEM_ENTRY, CARDS));

        assertThat(body).isEqualTo(PLAIN.readTree("{\"release\": null, \"confirmed\": null, \"cards\": []}"));
        assertThat(body.get("release").isNull())
                .as("present and null, not left out")
                .isTrue();
        assertThat(body.get("confirmed").isNull())
                .as("present and null, not left out")
                .isTrue();
    }

    /**
     * No mapping is exposed: no property of either answer, at any depth, is named after a code system of the code maps
     * ({@link ReferenceCodes.CodeSystem}) or after an outside file format.
     */
    @Test
    void noPropertyIsNamedAfterACodeSystem() throws Exception {
        Set<String> words = new TreeSet<>(Set.of("glass", "external", "mapped", "mapping"));
        for (ReferenceCodes.CodeSystem system : ReferenceCodes.CodeSystem.values()) {
            String name = system.name().toLowerCase(Locale.ROOT);
            words.add(name.replace("_", ""));
            words.add(name.split("_")[0]);
        }
        assertThat(words).contains("whonet", "vitek", "disalab", "vitekname", "vitekcode");

        for (String path : List.of(ORGANISMS, CARDS)) {
            Set<String> names = new TreeSet<>();
            collectPropertyNames(json(getAs(DIRECTOR, path)), names);
            assertThat(names).as(path).isNotEmpty();
            for (String name : names) {
                String plain = name.toLowerCase(Locale.ROOT).replace("_", "");
                assertThat(words).as("%s: property %s", path, name).noneMatch(plain::contains);
            }
        }
    }

    @Test
    void theExactPropertySetOfEachResponse() throws Exception {
        JsonNode organisms = json(getAs(HAEM_CHEM_HEAD, ORGANISMS));
        assertThat(organisms.propertyNames()).containsExactlyInAnyOrder("release", "confirmed", "organisms");
        assertThat(organisms.get("organisms")).isNotEmpty();
        for (JsonNode organism : organisms.get("organisms")) {
            assertThat(organism.propertyNames())
                    .as(organism.get("code").asString())
                    .containsExactlyInAnyOrder("code", "name", "group", "kind", "gram", "active", "replacedBy");
            assertThat(organism.get("group").propertyNames()).containsExactlyInAnyOrder("code", "labelParts", "active");
            assertThat(organism.at("/group/labelParts")).isNotEmpty();
            for (JsonNode part : organism.at("/group/labelParts")) {
                assertThat(part.propertyNames()).containsExactlyInAnyOrder("text", "italic");
            }
        }

        JsonNode cards = json(getAs(HAEM_CHEM_HEAD, CARDS));
        assertThat(cards.propertyNames()).containsExactlyInAnyOrder("release", "confirmed", "cards");
    }

    private static JsonNode groupOf(JsonNode file, String code) {
        for (JsonNode group : file.get("groups")) {
            if (group.get("code").asString().equals(code)) {
                return group;
            }
        }
        throw new AssertionError("no group " + code + " in the shipped file");
    }

    private static void collectPropertyNames(JsonNode node, Set<String> names) {
        if (node.isObject()) {
            for (String name : node.propertyNames()) {
                names.add(name);
                collectPropertyNames(node.get(name), names);
            }
        } else if (node.isArray()) {
            node.forEach(item -> collectPropertyNames(item, names));
        }
    }
}
