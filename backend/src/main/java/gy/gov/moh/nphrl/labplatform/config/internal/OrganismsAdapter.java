package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import gy.gov.moh.nphrl.labplatform.config.Organisms;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * The config module's {@link Organisms}: the {@code organism} and {@code organism_group} rows as the loader's ordered
 * path left them, which equal the current organisms release (5e (a), "What a reader may conclude"). Reads the database,
 * never the in-memory catalog (5e (d)), so only a committed load changes what it answers.
 */
@Service
class OrganismsAdapter implements Organisms {

    private final OrganismRepository organisms;
    private final OrganismGroupRepository groups;

    OrganismsAdapter(OrganismRepository organisms, OrganismGroupRepository groups) {
        this.organisms = organisms;
        this.groups = groups;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Organisms.Organism> list() {
        return organisms.findAllByOrderByDisplayOrderAsc().stream()
                .map(OrganismsAdapter::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Organisms.Organism> find(String code) {
        if (code == null || !ReferenceReleaseReader.CODE.matcher(code).matches()) {
            return Optional.empty();
        }
        return organisms.findById(code).map(OrganismsAdapter::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Group> groupOf(String code) {
        if (code == null || !ReferenceReleaseReader.CODE.matcher(code).matches()) {
            return Optional.empty();
        }
        return organisms
                .findById(code)
                .flatMap(organism -> groups.findById(organism.getGroupCode()))
                .map(OrganismsAdapter::view);
    }

    private static Organisms.Organism view(gy.gov.moh.nphrl.labplatform.config.internal.Organism row) {
        return new Organisms.Organism(
                row.getCode(),
                row.getName(),
                row.getGroupCode(),
                row.getKind(),
                row.getGram(),
                row.getReplacedBy(),
                row.isActive());
    }

    private static Group view(OrganismGroup row) {
        List<LabelRun> runs = new ArrayList<>();
        for (JsonNode run : row.getLabel()) {
            runs.add(new LabelRun(run.get("text").asString(), run.get("italic").booleanValue()));
        }
        return new Group(row.getCode(), runs, row.isActive());
    }
}
