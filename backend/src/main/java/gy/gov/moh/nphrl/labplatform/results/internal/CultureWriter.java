package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The culture part of result entry, moved verbatim out of {@link ResultService} (main-application plan, step M7.0a) so
 * that the steps that change how a culture's isolates and letters are written (stage 7) and the steps that change the
 * rest of the save (stage 5) do not edit the same lines. {@link ResultService#enter} calls it once, after the result is
 * saved and flushed and before either event is published, inside the entry's own transaction: this class opens none,
 * publishes nothing and logs nothing. It checks no permission of its own (the caller has checked {@code RESULT_ENTER}
 * and validated the attributes against the form); the interpretation setting's resolver checks {@code RESULT_ENTER} in
 * the department again before it writes (stage 7, step M7.1).
 *
 * <p><b>The letters</b> (stage 7, design choice (c)): per isolate with letters one {@code FORM_LETTERS} test
 * ({@code ast_test}: no card, the setting of the result's form version, the result's entry time and user, the isolate's
 * flag) and per letter one {@code ast_result} row with an id of its own ({@code TESTED}, the letter as category,
 * {@code NOT_RECORDED}, {@code REPORTED}, the isolate's flag). An antibiotic that was not tested or not reported has no
 * row.
 */
@Component
class CultureWriter {

    private final ResultIsolateRepository isolates;
    private final InterpretationSettings settings;
    private final AstTestRepository tests;
    private final AstResultRepository astResults;

    CultureWriter(
            ResultIsolateRepository isolates,
            InterpretationSettings settings,
            AstTestRepository tests,
            AstResultRepository astResults) {
        this.isolates = isolates;
        this.settings = settings;
        this.tests = tests;
        this.astResults = astResults;
    }

    /**
     * The entries of the test's isolates field as {@code result_isolate} rows, numbered from 1 in the order entered
     * (S3b.4); nothing for a test without one or a result without isolates. The attributes were validated against the
     * form, which allows at most three entries, each with an organism code, the screen flag and distinct phenotypes
     * (only with a complete screen). Each entry's {@code susceptibility} members (S3b.13: antibiotic code to S, I or R,
     * only antibiotics on the organism's panel, as the form's rules allow) are then saved as recorded, as the results of
     * that isolate's letters test (see the class comment); an absent member was not tested.
     *
     * @return the distinct phenotype codes over the saved isolates, sorted; empty when there are none (S3b.11)
     */
    SortedSet<String> saveIsolates(Result result, ResultForm form, JsonNode attributes) {
        SortedSet<String> recorded = new TreeSet<>();
        if (form.isolatesField() == null) {
            return recorded;
        }
        JsonNode entries = attributes.path(form.isolatesField());
        if (!entries.isArray() || entries.isEmpty()) {
            return recorded;
        }
        List<ResultIsolate> rows = new ArrayList<>();
        int position = 1;
        for (JsonNode entry : entries) {
            List<String> phenotypes = new ArrayList<>();
            entry.path("phenotypes").forEach(phenotype -> phenotypes.add(phenotype.asString()));
            rows.add(new ResultIsolate(
                    result,
                    position++,
                    entry.path("organism").asString(),
                    entry.path("screen_complete").booleanValue(),
                    phenotypes));
        }
        List<ResultIsolate> saved = isolates.saveAllAndFlush(rows);
        saved.forEach(isolate -> recorded.addAll(isolate.getPhenotypes()));
        saveLetters(result, saved, entries);
        return recorded;
    }

    /**
     * The rows of the entries' letters: one {@code FORM_LETTERS} test per isolate with letters, in isolate order, and one
     * result per letter, each flagged as its isolate. The setting is the result's form version's
     * ({@link InterpretationSettings#forFormVersion}), resolved once and only when there is a letter.
     */
    private void saveLetters(Result result, List<ResultIsolate> saved, JsonNode entries) {
        UUID setting = null;
        List<AstTest> newTests = new ArrayList<>();
        List<AstResult> newResults = new ArrayList<>();
        for (int i = 0; i < saved.size(); i++) {
            ResultIsolate isolate = saved.get(i);
            Set<Map.Entry<String, JsonNode>> letters =
                    entries.get(i).path("susceptibility").properties();
            if (letters.isEmpty()) {
                continue;
            }
            if (setting == null) {
                setting = settings.forFormVersion(result.getDepartmentId(), result.getFormSchemaId());
            }
            AstTest test = AstTest.formLetters(isolate, setting, result.getEnteredAt(), result.getEnteredBy());
            newTests.add(test);
            letters.forEach(letter -> newResults.add(AstResult.letter(
                    UuidV7.next(), letter.getKey(), letter.getValue().asString(), isolate.isSynthetic(), test)));
        }
        if (newTests.isEmpty()) {
            return;
        }
        tests.saveAllAndFlush(newTests);
        astResults.saveAllAndFlush(newResults);
    }
}
