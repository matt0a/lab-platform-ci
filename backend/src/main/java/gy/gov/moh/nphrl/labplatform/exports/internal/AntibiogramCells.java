package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The antibiogram's texts for the Microbiology PDF's antibiogram pages, from page 3 on (plan S3b.13, "Exports and the
 * PDF", D101, D118): each cell's lines, the AWaRe words, the sources line, the note and its conditional sentences, the
 * short-range line, the captions of a split panel and the empty texts, worded exactly as the dashboard's antibiogram
 * writes them ({@code frontend/src/features/amr/antibiogramView.ts}, the reference). The shared case file pins both
 * sides ({@code AntibiogramCellsTest}, {@code pdfParity.test.tsx}). One text is the PDF's own, with no screen
 * equivalent and so no shared case: {@link #CONTINUED}.
 *
 * <p>Figures only (D51, D71, D73, D75): nothing here orders, ranks or highlights an antibiotic, and no text depends on a
 * figure except the text of its own cell. A cell under the minimum reads "Too few" over the number tested, never a
 * percentage and never its S, I or R counts (the counts stay in {@link AmrSummaries.AntibiogramCell} for the record,
 * not for print). Antibiotic names are not written here: the page takes them from {@link AmrSummaries#antibiogram}
 * for the key's name cells only. Non-ASCII characters are written as escapes (the en dash, U+2013).
 */
final class AntibiogramCells {

    private AntibiogramCells() {}

    /** The page's heading. */
    static final String HEADING = "Antibiogram";

    /**
     * The heading of each antibiogram page after the first (PDF only, D118; the screen is one section and has no
     * equivalent), so a loose printed page says what it holds.
     */
    static final String CONTINUED = "Antibiogram, continued";

    /** What the figures are and how they are counted (as the dashboard's {@code ANTIBIOGRAM_DESCRIPTION}). */
    static final String DESCRIPTION = "Percent susceptible: of each organism's first isolates tested against an"
            + " antibiotic, the share recorded S. Each patient's first isolate of an organism in the period counts once,"
            + " across all specimens (CLSI M39). Intermediate (I) and resistant (R) results are not counted as"
            + " susceptible. Each cell shows the percentage and, under it, the number of first isolates tested. A"
            + " percentage needs at least 30 tested first isolates; below that the cell says Too few. Antibiotics are"
            + " listed in a fixed order by class, not by their figures.";

    /** Under the description while the panel is marked as invented ({@code ILLUSTRATIVE_PANEL_LINE}). */
    static final String ILLUSTRATIVE_PANEL_LINE = "Illustrative antibiotic panel: made up from the antibiotics NPHRL"
            + " Microbiology was seen to test, until Microbiology supplies its panels.";

    /** Always the start of the note under the last table ({@code ANTIBIOGRAM_NOTE}). */
    static final String NOTE = "A cell's tested count can be lower than the first isolates: some had no result for that"
            + " antibiotic, and NIT, NOR and FOS count urine isolates only.";

    /** A cell under the minimum: "Too few" over the number tested. */
    static final String TOO_FEW = "Too few";

    /** A cell with nothing tested. */
    static final String NO_RESULTS = "No results";

    /** An antibiotic not reported for the organism: an en dash. */
    static final String NOT_ON_PANEL = "–";

    /** After an antibiotic counted on urine isolates only, in the key ({@code URINE_ONLY_TEXT}). */
    static final String URINE_ONLY = "(urine isolates)";

    /** The organism column's header. */
    static final String ORGANISM = "Organism";

    /** The first-isolates column's header. */
    static final String FIRST_ISOLATES = "First isolates";

    /**
     * At most this many antibiotic columns per table; a larger panel is split, in panel order. The screen's
     * {@code MAX_ANTIBIOTIC_COLUMNS} (11 since the U5 browser review, decided by the main session; the plan's first
     * figure was 12); eleven 37 pt columns are also the most the PDF's content width holds.
     */
    static final int MAX_ANTIBIOTIC_COLUMNS = 11;

    /** The longest custom range, in days ({@code MAX_CUSTOM_DAYS}). */
    static final long MAX_CUSTOM_DAYS = 366;

    /** Within this many days of the longest custom range the short-range line suggests nothing. */
    static final long NEAR_LONGEST_DAYS = 7;

    private static final long SUGGEST_90_BELOW = 90;

    private static final String MOSTLY_TOO_FEW = "Most cells have fewer than 30 tested first isolates.";

    private static final String PERCENT = "PERCENT";

    /** Why a {@code PERCENT} cell under the minimum, or without a share, is refused (fixed: never the figures). */
    static final String SHARE_UNDER_THE_MINIMUM = "An antibiogram share below the minimum tested is never printed.";

    private static final String TOO_FEW_ISOLATES = "TOO_FEW_ISOLATES";

    private static final String NO_RESULTS_STATE = "NO_RESULTS";

    private static final String NOT_ON_PANEL_STATE = "NOT_ON_PANEL";

    /**
     * One cell as printed: one or two lines (the percentage, "Too few", "No results" or the dash, then the number
     * tested) and whether it is muted (every state but a percentage; one tone for every percentage).
     */
    record CellText(String state, List<String> lines, boolean muted) {

        CellText {
            Objects.requireNonNull(state, "state");
            lines = List.copyOf(lines);
        }
    }

    /**
     * One cell's lines, from its state and figures only: {@code PERCENT} "86.2%" over "146"; {@code TOO_FEW_ISOLATES}
     * "Too few" over "12" (never a share, never S, I or R); {@code NO_RESULTS} "No results"; {@code NOT_ON_PANEL} the en
     * dash, whatever counts the cell keeps.
     */
    static CellText cell(AmrSummaries.AntibiogramCell cell) {
        String tested = NumberText.count(cell.tested());
        return switch (cell.state()) {
            case NOT_ON_PANEL_STATE -> new CellText(cell.state(), List.of(NOT_ON_PANEL), true);
            case NO_RESULTS_STATE -> new CellText(cell.state(), List.of(NO_RESULTS), true);
            case PERCENT -> {
                // Refused here too, not only upstream (privacy review of U6): never a share under the minimum or
                // without one. A fixed message: the writer's caller turns it into a 500 with only the class logged.
                if (cell.susceptibleShare() == null || cell.tested() < AmrSummaries.MIN_ISOLATES) {
                    throw new IllegalStateException(SHARE_UNDER_THE_MINIMUM);
                }
                yield new CellText(
                        cell.state(), List.of(NumberText.tilePercent(cell.susceptibleShare()), tested), false);
            }
            case TOO_FEW_ISOLATES -> new CellText(cell.state(), List.of(TOO_FEW, tested), true);
            default -> throw new IllegalArgumentException("An antibiogram cell state the page does not know.");
        };
    }

    /** The WHO AWaRe group as a plain, neutral word: never a colour, an order or an emphasis. */
    static String awareWord(String group) {
        return switch (group) {
            case "ACCESS" -> "Access";
            case "WATCH" -> "Watch";
            case "RESERVE" -> "Reserve";
            default -> throw new IllegalArgumentException("An AWaRe group the page does not know.");
        };
    }

    /**
     * "Results as recorded, CLSI M100, 36th edition. AWaRe: the WHO grouping of antibiotics into Access, Watch and
     * Reserve (WHO AWaRe classification, 2025), shown as a label."; without a breakpoint edition the first sentence ends
     * after "recorded" ({@code sourcesLine}).
     */
    static String sourcesLine(String breakpoints, String awareEdition) {
        Objects.requireNonNull(awareEdition, "awareEdition");
        String recorded = breakpoints == null ? "Results as recorded." : "Results as recorded, " + breakpoints + ".";
        return recorded + " AWaRe: the WHO grouping of antibiotics into Access, Watch and Reserve (" + awareEdition
                + "), shown as a label.";
    }

    /**
     * "3 first isolates of organisms without a panel (for example streptococci and yeasts) are not listed."; the
     * singular for 1; null for 0 ({@code unpanelledSentence}).
     */
    static String unpanelledSentence(long count) {
        if (count <= 0) {
            return null;
        }
        return count == 1
                ? "1 first isolate of an organism without a panel (for example streptococci and yeasts) is not listed."
                : NumberText.count(count)
                        + " first isolates of organisms without a panel (for example streptococci and yeasts) are not"
                        + " listed.";
    }

    /**
     * "1 result for NIT, NOR or FOS on isolates other than urine is not counted.", "2 results ... are not counted.";
     * null for 0 ({@code excludedNonUrineSentence}).
     */
    static String excludedNonUrineSentence(long count) {
        if (count <= 0) {
            return null;
        }
        return count == 1
                ? "1 result for NIT, NOR or FOS on isolates other than urine is not counted."
                : NumberText.count(count)
                        + " results for NIT, NOR or FOS on isolates other than urine are not counted.";
    }

    /** The note's conditional sentences, in order: the unpanelled one, then the not-counted one. */
    static List<String> noteSentences(long unpanelledFirstIsolates, long excludedNonUrine) {
        List<String> sentences = new ArrayList<>(2);
        String unpanelled = unpanelledSentence(unpanelledFirstIsolates);
        if (unpanelled != null) {
            sentences.add(unpanelled);
        }
        String excluded = excludedNonUrineSentence(excludedNonUrine);
        if (excluded != null) {
            sentences.add(excluded);
        }
        return List.copyOf(sentences);
    }

    /** The note under the last table: {@link #NOTE}, then the conditional sentences. */
    static String note(long unpanelledFirstIsolates, long excludedNonUrine) {
        List<String> parts = new ArrayList<>();
        parts.add(NOTE);
        parts.addAll(noteSentences(unpanelledFirstIsolates, excludedNonUrine));
        return String.join(" ", parts);
    }

    /**
     * The cells the short-range line counts: those that show a figure or "Too few" (something tested, on the panel). A
     * {@code NOT_ON_PANEL} cell shows only the dash, so it counts neither way, whatever counts it keeps (decided by the
     * main session on 26 Nov 2026, {@code countsForShortRange}).
     */
    static boolean countsForShortRange(AmrSummaries.AntibiogramCell cell) {
        return !NOT_ON_PANEL_STATE.equals(cell.state()) && cell.tested() > 0;
    }

    /**
     * Above the first table when more than half of the counted cells ({@link #countsForShortRange}) are under the
     * minimum: below 90 days "... Choose 90 days or a longer custom range."; from 90 days "... Choose a longer custom
     * range (up to 366 days)."; from 359 days (within a week of the longest custom range) the first sentence alone.
     * Never a shorter range and never "this year". Null otherwise ({@code shortRangeLine}).
     *
     * @param days the period's length in days
     */
    static String shortRangeLine(AmrSummaries.Antibiogram antibiogram, long days) {
        long counted = 0;
        long tooFew = 0;
        for (AmrSummaries.AntibiogramPanel panel : antibiogram.panels()) {
            for (AmrSummaries.AntibiogramRow row : panel.organisms()) {
                for (AmrSummaries.AntibiogramCell cell : row.cells()) {
                    if (countsForShortRange(cell)) {
                        counted++;
                        if (TOO_FEW_ISOLATES.equals(cell.state())) {
                            tooFew++;
                        }
                    }
                }
            }
        }
        if (counted == 0 || tooFew * 2 <= counted) {
            return null;
        }
        if (days >= MAX_CUSTOM_DAYS - NEAR_LONGEST_DAYS) {
            return MOSTLY_TOO_FEW;
        }
        return days < SUGGEST_90_BELOW
                ? MOSTLY_TOO_FEW + " Choose 90 days or a longer custom range."
                : MOSTLY_TOO_FEW + " Choose a longer custom range (up to " + MAX_CUSTOM_DAYS + " days).";
    }

    /** One part of a panel's columns: from {@code start} (included) to {@code end} (excluded), in panel order. */
    record Part(int start, int end) {}

    /** The column parts of a panel of {@code count} antibiotics: [0, 11) and [11, 14) for 14; one part up to 11. */
    static List<Part> columnParts(int count) {
        List<Part> parts = new ArrayList<>();
        for (int start = 0; start < count; start += MAX_ANTIBIOTIC_COLUMNS) {
            parts.add(new Part(start, Math.min(count, start + MAX_ANTIBIOTIC_COLUMNS)));
        }
        return List.copyOf(parts);
    }

    /**
     * Each part's caption suffix, in order: ", antibiotics 1 to 11 of 14", ", antibiotics 12 to 14 of 14"; a part of one
     * antibiotic ", antibiotic 12 of 12"; null for a panel that is not split.
     */
    static List<String> captionSuffixes(int count) {
        List<Part> parts = columnParts(count);
        List<String> suffixes = new ArrayList<>();
        for (Part part : parts) {
            if (parts.size() == 1) {
                suffixes.add(null);
            } else if (part.end() - part.start() == 1) {
                suffixes.add(", antibiotic " + part.end() + " of " + count);
            } else {
                suffixes.add(", antibiotics " + (part.start() + 1) + " to " + part.end() + " of " + count);
            }
        }
        return Collections.unmodifiableList(suffixes);
    }

    /**
     * "No first isolates of Enterobacterales in 20 Oct - 18 Nov 2026." for a panel with no organisms, as runs: the
     * caption's runs as given (italic exactly where they say), between two upright runs ({@code groupEmptyText}).
     */
    static List<SummaryDocument.Run> groupEmptyText(
            List<AmrSummaries.AntibiogramLabelPart> labelParts, LocalDate firstDay, LocalDate lastDay) {
        List<SummaryDocument.Run> runs = new ArrayList<>();
        runs.add(new SummaryDocument.Run("No first isolates of ", false));
        for (AmrSummaries.AntibiogramLabelPart part : labelParts) {
            runs.add(new SummaryDocument.Run(part.text(), part.italic()));
        }
        runs.add(new SummaryDocument.Run(
                " " + NumberText.inPeriod(NumberText.dateRange(firstDay, lastDay)) + ".", false));
        return List.copyOf(runs);
    }

    /**
     * When no panel has an organism: "No first isolates of organisms with an antibiotic panel in 20 Oct - 18 Nov 2026.
     * Choose another time range." ("... time range or facility." with a facility chosen; {@code antibiogramEmptyText}).
     */
    static String emptyText(LocalDate firstDay, LocalDate lastDay, boolean facilityChosen) {
        return "No first isolates of organisms with an antibiotic panel "
                + NumberText.inPeriod(NumberText.dateRange(firstDay, lastDay)) + ". "
                + (facilityChosen ? SummaryTexts.CHOOSE_ANOTHER_RANGE_OR_FACILITY : SummaryTexts.CHOOSE_ANOTHER_RANGE);
    }

    /** Genus, then an optional lower-case epithet, then the rest ({@code organismParts}'s pattern). */
    private static final Pattern BINOMIAL = Pattern.compile("^([A-Z][a-z]+)(?= |$)(?: ([a-z]+))?(.*)$");

    /**
     * A row's organism name as runs, as the screen sets it ({@code organismParts}, {@code amrChartSpecs.ts}): genus and
     * species in italics and the rest upright ("Enterobacter cloacae" italic, " complex" upright); a genus alone or with
     * "species" has only the genus in italics; a name that does not start with a genus ("Other organism ...") stays
     * upright.
     */
    static List<SummaryDocument.Run> organismRuns(String name) {
        Matcher match = BINOMIAL.matcher(name);
        if (!match.matches() || "Other".equals(match.group(1))) {
            return List.of(new SummaryDocument.Run(name, false));
        }
        String genus = match.group(1);
        String epithet = match.group(2);
        String rest = match.group(3) == null ? "" : match.group(3);
        if (epithet == null || "species".equals(epithet)) {
            String after = (epithet == null ? "" : " " + epithet) + rest;
            return after.isEmpty()
                    ? List.of(new SummaryDocument.Run(genus, true))
                    : List.of(new SummaryDocument.Run(genus, true), new SummaryDocument.Run(after, false));
        }
        return rest.isEmpty()
                ? List.of(new SummaryDocument.Run(genus + " " + epithet, true))
                : List.of(new SummaryDocument.Run(genus + " " + epithet, true), new SummaryDocument.Run(rest, false));
    }

    /** True when no panel has an organism (or there is no panel): one empty text replaces the tables. */
    static boolean noOrganismsAtAll(AmrSummaries.Antibiogram antibiogram) {
        return antibiogram.panels().stream().allMatch(panel -> panel.organisms().isEmpty());
    }

    /** Every fixed text above, for the scans (D51, glyphs). */
    static List<String> fixedTexts() {
        return List.of(
                HEADING,
                CONTINUED,
                ORGANISM,
                FIRST_ISOLATES,
                DESCRIPTION,
                ILLUSTRATIVE_PANEL_LINE,
                NOTE,
                TOO_FEW,
                NO_RESULTS,
                NOT_ON_PANEL,
                URINE_ONLY,
                MOSTLY_TOO_FEW,
                "Access",
                "Watch",
                "Reserve");
    }
}
