package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.GroupEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.OrganismEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.Parsed;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The organisms' projection onto {@code organism_group} and {@code organism} (main-application plan, stage 6, 5e (a)
 * and (c); step M6.4), run by {@link ReferenceReleaseLoader}'s one ordered path, one release at a time. The kind holds
 * two stable lists; each follows the content rule of {@link StableRows}, the groups first, so an organism's group is
 * written before the organism.
 *
 * <ul>
 *   <li><b>A release</b> (step 4): groups, then organisms, created or updated by code; a release that changes an
 *       organism's {@code kind} is refused ({@link #kindChanged}): a taxonomic change gets a new code, which the old
 *       one names in {@code replacedBy} (5e (a)). The release's counts are the two tables' together.
 *   <li><b>The reconcile</b> with stored release S (step 3), and the refusal of rows outside release 1 when none is
 *       stored: as {@link StableRows}, for both tables, with the labels {@code Organism group} and {@code Organism}.
 * </ul>
 *
 * The written codes are reported as {@code organism_group/<code>} and {@code organism/<code>}, so a group and an
 * organism are never counted as one row. Writes through JPA only, in the loader's one transaction; logs nothing.
 */
@Component
class OrganismProjection implements ReferenceReleaseLoader.Projection {

    /** The tables' labels in the fixed messages (5e (a), "The fixed messages"). */
    static final String GROUP_LABEL = "Organism group";

    static final String ORGANISM_LABEL = "Organism";

    private final StableRows<OrganismGroup, GroupEntry> groups;
    private final StableRows<Organism, OrganismEntry> organisms;
    private final OrganismRepository organismRows;

    OrganismProjection(OrganismGroupRepository groupRepository, OrganismRepository organismRepository) {
        this.organismRows = organismRepository;
        this.groups = new StableRows<>(ReferenceKind.ORGANISMS, GROUP_LABEL, new GroupMapping(groupRepository));
        this.organisms =
                new StableRows<>(ReferenceKind.ORGANISMS, ORGANISM_LABEL, new OrganismMapping(organismRepository));
    }

    /**
     * A release that changes an organism's kind (5e (a): "It may not change an organism's {@code kind} (refused)").
     * Names the release and the code only.
     */
    static String kindChanged(int release, String code) {
        return "Release " + release + " of " + ReferenceKind.ORGANISMS.fileStem() + " changes the kind of organism "
                + code + ". An organism's kind never changes: list it under a new code, and name that code in"
                + " replacedBy.";
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        Parsed release = parse(stored);
        Set<String> restored = new LinkedHashSet<>();
        groups.reconcile(release.groups(), storedId, stored.number(), unseenAfter)
                .forEach(code -> restored.add("organism_group/" + code));
        organisms
                .reconcile(release.organisms(), storedId, stored.number(), unseenAfter)
                .forEach(code -> restored.add("organism/" + code));
        return restored;
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // A new kind's refusal names release 1 whatever the number of files (Erratum 2 to 5e, E32, New (5)).
        Parsed release = parse(first);
        groups.refuseRowsOutside(release.groups());
        organisms.refuseRowsOutside(release.organisms());
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // Both stable tables, the groups first (step M6.9b).
        groups.refuseForeignReleaseIds(storedIds);
        organisms.refuseForeignReleaseIds(storedIds);
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        Parsed parsed = parse(release);
        refuseKindChanges(release.number(), parsed);
        ReferenceReleaseLoader.Counts groupCounts = groups.project(parsed.groups(), releaseId);
        ReferenceReleaseLoader.Counts organismCounts = organisms.project(parsed.organisms(), releaseId);
        Set<String> written = new LinkedHashSet<>();
        groupCounts.written().forEach(code -> written.add("organism_group/" + code));
        organismCounts.written().forEach(code -> written.add("organism/" + code));
        return new ReferenceReleaseLoader.Counts(
                groupCounts.added() + organismCounts.added(),
                groupCounts.changed() + organismCounts.changed(),
                groupCounts.retired() + organismCounts.retired(),
                written);
    }

    /** Refuses a release whose entry gives an existing organism (as the release before it left it) another kind. */
    private void refuseKindChanges(int release, Parsed parsed) {
        Map<String, Organism> rows = new HashMap<>();
        organismRows.findAll().forEach(row -> rows.put(row.getCode(), row));
        for (OrganismEntry entry : parsed.organisms()) {
            Organism row = rows.get(entry.code());
            if (row != null && row.getKind() != entry.kind()) {
                throw new ConfigLoadException(kindChanged(release, entry.code()));
            }
        }
    }

    private static Parsed parse(ReleaseFile release) {
        return OrganismReleaseFile.parse(release.content(), release.path());
    }

    /** {@code organism_group} for {@link StableRows}. */
    private record GroupMapping(OrganismGroupRepository repository)
            implements StableRows.Mapping<OrganismGroup, GroupEntry> {

        @Override
        public Map<String, OrganismGroup> rows() {
            Map<String, OrganismGroup> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(GroupEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(GroupEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(OrganismGroup row) {
            return row.isActive();
        }

        @Override
        public boolean matches(OrganismGroup row, GroupEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(OrganismGroup row, GroupEntry entry) {
            row.update(entry);
        }

        @Override
        public OrganismGroup create(GroupEntry entry, UUID releaseId) {
            return new OrganismGroup(entry, releaseId);
        }

        @Override
        public UUID releaseId(OrganismGroup row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(OrganismGroup row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(OrganismGroup row) {
            repository.save(row);
        }
    }

    /** {@code organism} for {@link StableRows}. */
    private record OrganismMapping(OrganismRepository repository)
            implements StableRows.Mapping<Organism, OrganismEntry> {

        @Override
        public Map<String, Organism> rows() {
            Map<String, Organism> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(OrganismEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(OrganismEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(Organism row) {
            return row.isActive();
        }

        @Override
        public boolean matches(Organism row, OrganismEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(Organism row, OrganismEntry entry) {
            row.update(entry);
        }

        @Override
        public Organism create(OrganismEntry entry, UUID releaseId) {
            return new Organism(entry, releaseId);
        }

        @Override
        public UUID releaseId(Organism row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(Organism row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(Organism row) {
            repository.save(row);
        }
    }
}
