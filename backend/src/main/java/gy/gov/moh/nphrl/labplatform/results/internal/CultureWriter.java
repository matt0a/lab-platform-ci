package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The culture part of result entry, moved verbatim out of {@link ResultService} (main-application plan, step M7.0a) so
 * that the steps that change how a culture's isolates and letters are written (stage 7) and the steps that change the
 * rest of the save (stage 5) do not edit the same lines. {@link ResultService#enter} calls it once, after the result is
 * saved and flushed and before either event is published, inside the entry's own transaction: this class opens none,
 * publishes nothing, logs nothing and checks no permission (the caller has checked {@code RESULT_ENTER} and validated
 * the attributes against the form).
 */
@Component
class CultureWriter {

    private final ResultIsolateRepository isolates;
    private final ResultIsolateSusceptibilityRepository susceptibilities;

    CultureWriter(ResultIsolateRepository isolates, ResultIsolateSusceptibilityRepository susceptibilities) {
        this.isolates = isolates;
        this.susceptibilities = susceptibilities;
    }

    /**
     * The entries of the test's isolates field as {@code result_isolate} rows, numbered from 1 in the order entered
     * (S3b.4); nothing for a test without one or a result without isolates. The attributes were validated against the
     * form, which allows at most three entries, each with an organism code, the screen flag and distinct phenotypes
     * (only with a complete screen). Each entry's {@code susceptibility} members (S3b.13: antibiotic code to S, I or R,
     * only antibiotics on the organism's panel, as the form's rules allow) are then saved as
     * {@code result_isolate_susceptibility} rows of that isolate, as recorded; an absent member was not tested.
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
        List<ResultIsolateSusceptibility> letters = new ArrayList<>();
        for (int i = 0; i < saved.size(); i++) {
            ResultIsolate isolate = saved.get(i);
            entries.get(i)
                    .path("susceptibility")
                    .properties()
                    .forEach(letter -> letters.add(new ResultIsolateSusceptibility(
                            isolate, letter.getKey(), letter.getValue().asString())));
        }
        if (!letters.isEmpty()) {
            susceptibilities.saveAllAndFlush(letters);
        }
        return recorded;
    }
}
