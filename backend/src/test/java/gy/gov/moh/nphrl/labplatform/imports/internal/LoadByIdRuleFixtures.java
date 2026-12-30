package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.NewBatch;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportLoadLookup.FoundLoad;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc.StagedRow;
import gy.gov.moh.nphrl.labplatform.results.ImportBatchContext;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Planted classes for {@link LoadByIdRuleTest}, and one for {@code DataAccessArchitectureTest} (main-application plan 5c,
 * step S5.10u; Erratum 7, E185). Some carry the mapping annotations of a real handler, none a stereotype, so no
 * application context picks them up; they are only read as class files and never run.
 */
final class LoadByIdRuleFixtures {

    private LoadByIdRuleFixtures() {}

    /** E138's fault: the load's rows are read before the lookup is asked. */
    static final class ReadsBeforeTheLookup {

        private final ImportLoadLookup lookup;
        private final ImportRowJdbc rows;

        ReadsBeforeTheLookup(ImportLoadLookup lookup, ImportRowJdbc rows) {
            this.lookup = lookup;
            this.rows = rows;
        }

        @GetMapping("/api/v1/imports/{id}/planted-before")
        int planted(@PathVariable("id") String id, @RequestParam("department") String department) {
            List<StagedRow> read = rows.rows(UUID.fromString(department), UUID.fromString(id));
            lookup.require(id);
            return read.size();
        }
    }

    /**
     * Codex's fault: the lookup stands before the read, but only one branch runs it, so the other reads a load nobody
     * looked up. An order of instructions does not show it.
     */
    static final class LooksUpOnOneBranchOnly {

        private final ImportLoadLookup lookup;
        private final ImportRowJdbc rows;

        LooksUpOnOneBranchOnly(ImportLoadLookup lookup, ImportRowJdbc rows) {
            this.lookup = lookup;
            this.rows = rows;
        }

        @GetMapping("/api/v1/imports/{id}/planted-branch")
        int planted(
                @PathVariable("id") String id,
                @RequestParam("department") String department,
                @RequestParam(name = "check", required = false) String check) {
            if (check != null) {
                lookup.require(id);
            }
            return rows.rows(UUID.fromString(department), UUID.fromString(id)).size();
        }
    }

    /** A bare-id read handed on as a method reference: nothing calls it here. */
    static final class HandsTheReadOn {

        private final ImportBatchJdbc batches;

        HandsTheReadOn(ImportBatchJdbc batches) {
            this.batches = batches;
        }

        BiFunction<UUID, UUID, Optional<ImportBatchJdbc.BatchRow>> planted() {
            return batches::find;
        }
    }

    /** An SQL class with a new method that names a load by its id, and one that takes the lookup's value. */
    static final class NamesALoadByItsId {

        int byItsId(UUID departmentId, UUID loadId) {
            return departmentId.compareTo(loadId);
        }

        int byTheLookupsValue(FoundLoad load, int limit) {
            return load.row().batchNo() + limit;
        }
    }

    /** An SQL class whose methods take the proof for one load and also the id of another, in three forms. */
    static final class TakesTheValueAndAnotherId {

        /** A record that holds an id beside other things. */
        record Another(String note, UUID id) {}

        int andAnId(FoundLoad load, UUID other) {
            return load.id().compareTo(other);
        }

        int andAListOfIds(FoundLoad load, List<UUID> others) {
            return load.row().batchNo() + others.size();
        }

        int andARecordThatHoldsOne(FoundLoad load, Another other) {
            return load.id().compareTo(other.id());
        }
    }

    /** Keeps the proof of one request for another. */
    static final class KeepsAFoundLoad {

        private FoundLoad kept;

        void keep(FoundLoad load) {
            this.kept = load;
        }

        FoundLoad kept() {
            return kept;
        }
    }

    /** Takes a load's results back through the results module, for a load named by whatever id its caller put there. */
    static final class ReachesTheResultsOfALoad {

        private final ImportedResults results;

        ReachesTheResultsOfALoad(ImportedResults results) {
            this.results = results;
        }

        int planted(ImportBatchContext ofAnId) {
            return results.deleteInserted(ofAnId).deleted();
        }
    }

    /**
     * A class of this package of the kind of {@code ImportTransactionSql}, with a statement on a load's staged rows. For
     * {@code DataAccessArchitectureTest}, which names it by its text (this package's classes are closed to it).
     */
    static final class HoldsAStatementOnTheRows {

        private static final String ROWS = "SELECT count(*) FROM import_row WHERE batch_id = :batch";

        String planted() {
            return ROWS;
        }
    }

    /**
     * One class with two methods that insert rows by a bare id. The test treats the first as a listed caller; the second
     * is not, and makes its call once directly and once in a lambda.
     */
    static final class OneMethodListedAndOneNot {

        private final ImportRowJdbc rows;

        OneMethodListedAndOneNot(ImportRowJdbc rows) {
            this.rows = rows;
        }

        int listed(UUID departmentId, UUID loadId) {
            return rows.insert(departmentId, loadId, List.of());
        }

        int notListed(UUID departmentId, List<UUID> loadIds) {
            int first = rows.insert(departmentId, loadIds.getFirst(), List.of());
            return first
                    + loadIds.stream()
                            .mapToInt(loadId -> rows.insert(departmentId, loadId, List.of()))
                            .sum();
        }
    }

    /** Lists a department's loads and answers one of them by its id: a way round the lookup. */
    static final class PicksALoadOutOfTheList {

        private final ImportBatchJdbc batches;

        PicksALoadOutOfTheList(ImportBatchJdbc batches) {
            this.batches = batches;
        }

        @GetMapping("/api/v1/imports/{id}/planted-pick")
        int planted(@PathVariable("id") String id, @RequestParam("department") String department) {
            return batches.list(UUID.fromString(department), null, null, 1000).stream()
                    .filter(row -> row.id().toString().equals(id))
                    .findFirst()
                    .orElseThrow()
                    .batchNo();
        }
    }

    /** Asks whether a file with a given fingerprint was loaded, which only the upload of that file may. */
    static final class AsksWhetherAFileWasLoaded {

        private final ImportBatchJdbc batches;

        AsksWhetherAFileWasLoaded(ImportBatchJdbc batches) {
            this.batches = batches;
        }

        boolean planted(UUID departmentId, String fingerprint) {
            return batches.earlierLoadOfTheSameFile(departmentId, "glucose", fingerprint)
                    .isPresent();
        }
    }

    /** Keeps the row it took out of the value, and with it the file's fingerprint and the uploader's id; and a new load. */
    static final class KeepsALoadsRow {

        private BatchRow kept;
        private NewBatch toInsert;

        void keep(FoundLoad load, NewBatch batch) {
            this.kept = load.row();
            this.toInsert = batch;
        }

        BatchRow kept() {
            return kept;
        }

        NewBatch toInsert() {
            return toInsert;
        }
    }

    /** Handlers that would send a load's row whole, in five forms, and one that answers a number of it. */
    static final class AnswersALoadsRow {

        /** An answer with a row among its components. */
        record Page(int number, List<BatchRow> rows) {}

        private final ImportLoadLookup lookup;

        AnswersALoadsRow(ImportLoadLookup lookup) {
            this.lookup = lookup;
        }

        @GetMapping("/planted/row")
        BatchRow directly() {
            return lookup.require("").row();
        }

        @GetMapping("/planted/row-in-an-argument")
        ResponseEntity<BatchRow> inATypeArgument() {
            return ResponseEntity.ok(lookup.require("").row());
        }

        @GetMapping("/planted/row-in-a-record")
        Page inARecord() {
            return new Page(1, List.of(lookup.require("").row()));
        }

        @GetMapping("/planted/value")
        FoundLoad theValueItself() {
            return lookup.require("");
        }

        @GetMapping("/planted/new-load")
        NewBatch aLoadToInsert() {
            return null;
        }

        @GetMapping("/planted/number")
        int theNumberOnly() {
            return lookup.require("").row().batchNo();
        }
    }
}
