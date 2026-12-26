package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The cumulative antibiogram of Microbiology over one period (plan S3b.13, "The metric: {@code amr.antibiogram}"): per
 * organism group with an antibiotic panel in the current culture form version, per organism of that group with at
 * least one first isolate, and per antibiotic of the group's panel, the number of first isolates tested and the share
 * recorded S. Returned by {@code GET /api/v1/metrics/amr.antibiogram}.
 *
 * <p>First isolate only (CLSI M39): one isolate per patient and organism over the period, across every facility and
 * specimen, deduplicated nationally before any facility filter (the S3b.7 key of {@code amr.top_organisms}). A share
 * is given only from {@link AmrFigures#MIN_ISOLATES} tested first isolates up. Antibiotics recorded for urine isolates
 * only count urine first isolates only.
 *
 * <p>Figures only (D51, D71, D75): panels, organisms and antibiotics keep the form's and the reference list's fixed
 * order, which never depends on any figure. Aggregates only: no patient code, accession number, patient key or row
 * id.
 *
 * @param metric always {@code amr.antibiogram}
 * @param department department code ({@code micro})
 * @param range the period
 * @param facility the facility code the figures are filtered to, or null for every facility (national)
 * @param minimumTested the fewest tested first isolates a share is given for ({@link AmrFigures#MIN_ISOLATES})
 * @param breakpoints the breakpoint edition of the current form version's panels; null without panels
 * @param awareEdition the WHO AWaRe edition the groups come from
 * @param illustrativePanel true while the current form version marks its panel as invented
 * @param unpanelledFirstIsolates first isolates of organisms whose group has no panel (not listed)
 * @param excludedNonUrine letters for urine-only antibiotics on first isolates that are not urine (not counted)
 * @param panels every panel of the current form version, in its order, even without organisms
 */
@Schema(
        name = "AmrAntibiogramResult",
        description =
                "The cumulative antibiogram of Microbiology over one period (CLSI M39): per organism group with an"
                        + " antibiotic panel in the current culture form, per organism with a first isolate and per antibiotic of"
                        + " the panel, the first isolates tested and the share recorded S. First isolate per patient and"
                        + " organism over the period, across specimens, deduplicated nationally before any facility filter. No"
                        + " share below minimumTested tested first isolates. Panels, organisms and antibiotics keep the form's"
                        + " and the reference list's fixed order, which ranks nothing. Aggregates only, never patient"
                        + " identifiers.",
        requiredProperties = {
            "metric",
            "department",
            "range",
            "facility",
            "minimumTested",
            "breakpoints",
            "awareEdition",
            "illustrativePanel",
            "unpanelledFirstIsolates",
            "excludedNonUrine",
            "panels"
        })
record AmrAntibiogramResponse(
        @Schema(allowableValues = {"amr.antibiogram"}) String metric,

        @Schema(description = "Department code") String department,

        Range range,

        @Schema(
                types = {"string", "null"},
                description = "The facility code the figures are filtered to, or null for every facility (national)")
        String facility,

        @Schema(description = "The fewest tested first isolates a share is given for (30)", minimum = "1")
        int minimumTested,

        @Schema(
                types = {"string", "null"},
                description = "The breakpoint edition of the current culture form's panels, e.g. CLSI M100, 36th"
                        + " edition; null when the form has no panels")
        String breakpoints,

        @Schema(description = "The WHO AWaRe edition the groups come from, e.g. WHO AWaRe classification, 2025")
        String awareEdition,

        @Schema(description = "true while the current culture form marks its antibiotic panel as illustrative")
        boolean illustrativePanel,

        @Schema(
                minimum = "0",
                description = "First isolates of organisms whose group has no antibiotic panel; they are not listed")
        long unpanelledFirstIsolates,

        @Schema(
                minimum = "0",
                description = "Results for antibiotics counted on urine isolates only (NIT, NOR, FOS) recorded on first"
                        + " isolates of other specimens; they are not counted")
        long excludedNonUrine,

        @Schema(description = "Every panel of the current culture form, in its order, even without organisms")
        List<AmrAntibiogramPanel> panels) {

    static final String METRIC = "amr.antibiogram";

    /** A share is given: at least the minimum tested. */
    static final String PERCENT = "PERCENT";

    /** Tested, but fewer than the minimum: no share. */
    static final String TOO_FEW_ISOLATES = "TOO_FEW_ISOLATES";

    /** No first isolate of the organism has a counted letter for the antibiotic. */
    static final String NO_RESULTS = "NO_RESULTS";

    /** The antibiotic is not reported for the organism (an exclusion of the current form version). */
    static final String NOT_ON_PANEL = "NOT_ON_PANEL";

    static final Set<String> STATES = Set.of(PERCENT, TOO_FEW_ISOLATES, NO_RESULTS, NOT_ON_PANEL);

    AmrAntibiogramResponse {
        Objects.requireNonNull(metric, "metric");
        Objects.requireNonNull(department, "department");
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(awareEdition, "awareEdition");
        if (unpanelledFirstIsolates < 0 || excludedNonUrine < 0) {
            throw new IllegalArgumentException("counts must be non-negative");
        }
        if (minimumTested < AmrFigures.MIN_ISOLATES) {
            throw new IllegalArgumentException("minimumTested is below the AMR minimum");
        }
        panels = List.copyOf(panels);
        for (AmrAntibiogramPanel panel : panels) {
            for (AmrAntibiogramRow row : panel.organisms()) {
                for (AmrAntibiogramCell cell : row.cells()) {
                    if (cell.susceptibleShare() != null && cell.tested() < minimumTested) {
                        throw new IllegalArgumentException("no share below the minimum tested");
                    }
                }
            }
        }
    }

    /**
     * One organism group's table.
     *
     * @param group the organism group code, e.g. {@code ENTEROBACTERALES}
     * @param label the caption's runs joined, for messages and accessible names
     * @param labelParts the caption as runs, each saying whether it is set in italics
     * @param antibiotics the columns: the group's panel in the form's order, then antibiotics recorded under an older
     *     form version and no longer on the panel, in the reference list's order
     * @param organisms the group's organisms with at least one first isolate, in the form's organism order
     */
    @Schema(
            name = "AmrAntibiogramPanel",
            description = "One organism group's table of the antibiogram",
            requiredProperties = {"group", "label", "labelParts", "antibiotics", "organisms"})
    record AmrAntibiogramPanel(
            @Schema(description = "Organism group code, e.g. ENTEROBACTERALES")
            String group,

            @Schema(description = "The caption's runs joined, for messages and accessible names")
            String label,

            @Schema(description = "The caption as runs of text, each saying whether it is set in italics")
            List<AmrAntibiogramLabelPart> labelParts,

            @Schema(
                    description = "The columns: the group's panel in the form's order, then antibiotics recorded under"
                            + " an older form version and no longer on the panel, in the reference list's order")
            List<AmrAntibiogramAntibiotic> antibiotics,

            @Schema(
                    description =
                            "The group's organisms with at least one first isolate, in the form's organism" + " order")
            List<AmrAntibiogramRow> organisms) {

        AmrAntibiogramPanel {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(label, "label");
            labelParts = List.copyOf(labelParts);
            antibiotics = List.copyOf(antibiotics);
            organisms = List.copyOf(organisms);
            for (AmrAntibiogramRow row : organisms) {
                if (row.cells().size() != antibiotics.size()) {
                    throw new IllegalArgumentException("one cell per antibiotic");
                }
                for (int i = 0; i < antibiotics.size(); i++) {
                    if (!row.cells()
                            .get(i)
                            .antibiotic()
                            .equals(antibiotics.get(i).code())) {
                        throw new IllegalArgumentException("cells in the order of the antibiotics");
                    }
                }
            }
        }
    }

    /** One run of a caption: its text and whether it is set in italics. */
    @Schema(
            name = "AmrAntibiogramLabelPart",
            description = "One run of a caption: its text and whether it is set in italics",
            requiredProperties = {"text", "italic"})
    record AmrAntibiogramLabelPart(
            @Schema(description = "The run's text") String text,

            @Schema(description = "true: set in italics (organism names)")
            boolean italic) {

        AmrAntibiogramLabelPart {
            Objects.requireNonNull(text, "text");
        }
    }

    /**
     * One column: an antibiotic of the reference list.
     *
     * @param code the antibiotic code, e.g. {@code CIP}
     * @param name the reference list's name (never a form version's own title)
     * @param awareGroup the WHO AWaRe group, {@code ACCESS}, {@code WATCH} or {@code RESERVE}; a plain label
     * @param urineOnly true when only urine first isolates count for it
     */
    @Schema(
            name = "AmrAntibiogramAntibiotic",
            description = "One column: an antibiotic of the reference list",
            requiredProperties = {"code", "name", "awareGroup", "urineOnly"})
    record AmrAntibiogramAntibiotic(
            @Schema(description = "Antibiotic code (the WHONET code), e.g. CIP")
            String code,

            @Schema(description = "The reference list's name")
            String name,

            @Schema(
                    description = "The WHO AWaRe group, shown as a plain label",
                    allowableValues = {"ACCESS", "WATCH", "RESERVE"})
            String awareGroup,

            @Schema(description = "true: only urine first isolates count for it")
            boolean urineOnly) {

        AmrAntibiogramAntibiotic {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(awareGroup, "awareGroup");
        }
    }

    /**
     * One organism's row.
     *
     * @param code organism code
     * @param name the organism's label in the current form version
     * @param firstIsolates its first isolates (as {@code amr.top_organisms} counts them)
     * @param cells one per antibiotic of the panel, in the same order
     */
    @Schema(
            name = "AmrAntibiogramRow",
            description = "One organism's row of the antibiogram",
            requiredProperties = {"code", "name", "firstIsolates", "cells"})
    record AmrAntibiogramRow(
            @Schema(description = "Organism code") String code,

            @Schema(description = "Organism name (its label in the current culture form)")
            String name,

            @Schema(
                    minimum = "1",
                    description = "First isolates of the organism (as amr.top_organisms counts them), with or without"
                            + " results")
            long firstIsolates,

            @Schema(description = "One cell per column of the panel, in the same order")
            List<AmrAntibiogramCell> cells) {

        AmrAntibiogramRow {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            if (firstIsolates < 1) {
                throw new IllegalArgumentException("a listed organism has a first isolate");
            }
            cells = List.copyOf(cells);
        }
    }

    /**
     * One cell: the first isolates of the row's organism tested against the column's antibiotic.
     *
     * @param antibiotic the antibiotic code
     * @param state {@link #PERCENT}, {@link #TOO_FEW_ISOLATES}, {@link #NO_RESULTS} or {@link #NOT_ON_PANEL}
     * @param tested first isolates with a counted letter: {@code susceptible + intermediate + resistant}
     * @param susceptibleShare {@code susceptible / tested} at full precision; null unless {@link #PERCENT}
     */
    @Schema(
            name = "AmrAntibiogramCell",
            description = "The first isolates of the row's organism tested against the column's antibiotic",
            requiredProperties = {
                "antibiotic",
                "state",
                "tested",
                "susceptible",
                "intermediate",
                "resistant",
                "susceptibleShare"
            })
    record AmrAntibiogramCell(
            @Schema(description = "Antibiotic code of the column")
            String antibiotic,

            @Schema(
                    description = "PERCENT: a share is given; TOO_FEW_ISOLATES: tested, but fewer than minimumTested;"
                            + " NO_RESULTS: nothing tested; NOT_ON_PANEL: not reported for this organism",
                    allowableValues = {"PERCENT", "TOO_FEW_ISOLATES", "NO_RESULTS", "NOT_ON_PANEL"})
            String state,

            @Schema(
                    minimum = "0",
                    description = "First isolates with a counted result: susceptible + intermediate + resistant")
            long tested,

            @Schema(minimum = "0", description = "Recorded S")
            long susceptible,

            @Schema(minimum = "0", description = "Recorded I (tested, not susceptible)")
            long intermediate,

            @Schema(minimum = "0", description = "Recorded R (tested, not susceptible)")
            long resistant,

            @Schema(
                    types = {"number", "null"},
                    minimum = "0",
                    maximum = "1",
                    description = "susceptible / tested at full precision (0 to 1); null unless the state is PERCENT")
            Double susceptibleShare) {

        AmrAntibiogramCell {
            Objects.requireNonNull(antibiotic, "antibiotic");
            if (!STATES.contains(Objects.requireNonNull(state, "state"))) {
                throw new IllegalArgumentException("state must be a cell state");
            }
            if (susceptible < 0 || intermediate < 0 || resistant < 0) {
                throw new IllegalArgumentException("counts must be non-negative");
            }
            if (tested != susceptible + intermediate + resistant) {
                throw new IllegalArgumentException("tested is S + I + R");
            }
            if ((susceptibleShare != null) != state.equals(PERCENT)) {
                throw new IllegalArgumentException("a share exactly in a PERCENT cell");
            }
        }
    }
}
