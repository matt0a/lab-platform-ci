package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramAntibiotic;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramCell;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramLabelPart;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramPanel;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrValue;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.CategoryCount;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.PhenotypeShare;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismMonth;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.SpecimenCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.TopFive;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Rate;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics.Antibiotic;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.AntibioticPanels;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * The AMR figures (plan Stage 3b definitions, step S3b.7) from the aggregated rows of {@link AmrMetricsJdbc}, without
 * a database: pure functions, unit-tested with hand-checked fixtures ({@code AmrFiguresTest}).
 *
 * <p>The plan's definitions are the contract, and the codes they name are fixed here: the culture categories (the
 * culture's {@code interpretationField}), the specimen groups (blood, urine, everything else), the priority phenotypes
 * (ESBL, CRE, MRSA) and the fewer-than-30 rule. Organism groups and which phenotype applies to which organism are not:
 * they come from each result's own form version ({@code x-enum-groups}, {@code x-eligible-groups}).
 */
final class AmrFigures {

    /** The categories of a culture, in display order (plan, "Culture"). */
    static final List<String> CATEGORIES = List.of(
            "NO_GROWTH", "NO_SIGNIFICANT_GROWTH", "MIXED_GROWTH", "CONTAMINATED", "ORGANISM_ISOLATED", "REJECTED");

    /** No culture was performed; left out of every denominator. */
    static final String REJECTED = "REJECTED";

    /** The positive category of positivity, and the only one that records organisms. */
    static final String ORGANISM_ISOLATED = "ORGANISM_ISOLATED";

    /** The numerator of blood-culture contamination (the recorded classification; no organism-list proxy). */
    static final String CONTAMINATED = "CONTAMINATED";

    /** The specimen groups and their labels, in display order; every other specimen is {@code OTHER}. */
    static final Map<String, String> SPECIMENS = orderedMap("BLOOD", "Blood", "URINE", "Urine", "OTHER", "Other");

    static final String BLOOD = "BLOOD";

    /** The priority phenotypes of {@code amr.priority_resistance}, one series each (plan, metric matrix). */
    static final List<String> PRIORITY_PHENOTYPES = List.of("ESBL", "CRE", "MRSA");

    /**
     * Below this many screened first isolates a phenotype share is not given, only the "too few isolates" flag (the
     * fewer-than-30 rule agreed with the head of Microbiology, CLSI M39; docs/QUESTIONNAIRE_FINDINGS.md section 3).
     */
    static final int MIN_ISOLATES = AmrSummaries.MIN_ISOLATES;

    /** The facility key of cultures whose sample names no facility (never a facility code: those start [A-Z0-9]). */
    static final String NO_FACILITY = "_NONE";

    static final String NO_FACILITY_LABEL = "No facility recorded";

    private AmrFigures() {}

    /**
     * Cultures of one (month, facility, specimen group, category).
     *
     * @param month Guyana calendar month of {@code received_at}, {@code YYYY-MM}
     * @param facility facility code, or null when the sample names none
     * @param specimen specimen group: {@code BLOOD}, {@code URINE} or {@code OTHER}
     * @param category the culture's category
     */
    record CultureRow(String month, String facility, String specimen, String category, long n) {

        CultureRow {
            Objects.requireNonNull(month, "month");
            Objects.requireNonNull(specimen, "specimen");
            Objects.requireNonNull(category, "category");
        }
    }

    /**
     * First isolates (already deduplicated, already filtered by facility) of one (month, facility, form version,
     * organism, screen, phenotype set).
     */
    record IsolateRow(
            String month,
            String facility,
            UUID formSchemaId,
            String organism,
            boolean screenComplete,
            Set<String> phenotypes,
            long n) {

        IsolateRow {
            Objects.requireNonNull(month, "month");
            Objects.requireNonNull(formSchemaId, "formSchemaId");
            Objects.requireNonNull(organism, "organism");
            phenotypes = Set.copyOf(phenotypes);
        }
    }

    /**
     * First isolates of one (month, facility, form version, organism, specimen group) under the four deduplication keys
     * of {@code amr.organisms} (plan S3b.15), already filtered by facility. Every row holds at least one isolate that is
     * first under the finest key (patient, organism, specimen group, month); each count is how many of them are first
     * under its key.
     *
     * @param month Guyana calendar month of {@code received_at}, {@code YYYY-MM}
     * @param facility facility code, or null when the sample names none
     * @param specimen specimen group: {@code BLOOD}, {@code URINE} or {@code OTHER}
     * @param firstOverall first per (patient, organism) over the period (the {@code amr.top_organisms} key)
     * @param firstInSpecimen first per (patient, organism, specimen group)
     * @param firstInMonth first per (patient, organism, month)
     * @param firstInSpecimenMonth first per (patient, organism, specimen group, month)
     */
    record OrganismIsolateRow(
            String month,
            String facility,
            UUID formSchemaId,
            String organism,
            String specimen,
            long firstOverall,
            long firstInSpecimen,
            long firstInMonth,
            long firstInSpecimenMonth) {

        OrganismIsolateRow {
            Objects.requireNonNull(month, "month");
            Objects.requireNonNull(formSchemaId, "formSchemaId");
            Objects.requireNonNull(organism, "organism");
            if (!SPECIMENS.containsKey(Objects.requireNonNull(specimen, "specimen"))) {
                throw new IllegalArgumentException("specimen must be a specimen group");
            }
            if (firstOverall < 0 || firstInSpecimen < 0 || firstInMonth < 0 || firstInSpecimenMonth < 0) {
                throw new IllegalArgumentException("counts must be non-negative");
            }
        }
    }

    /** The figures of {@code amr.organisms} (plan S3b.15): the parts of {@link AmrOrganismsResponse}. */
    record Organisms(
            SpecimenCounts total, List<OrganismMonth> months, List<OrganismCounts> organisms, TopFive topFive) {

        Organisms {
            Objects.requireNonNull(total, "total");
            Objects.requireNonNull(topFive, "topFive");
            months = List.copyOf(months);
            organisms = List.copyOf(organisms);
        }
    }

    /** At most this many organisms per specimen view of the organisms chart. */
    static final int TOP_ORGANISMS_SHOWN = 5;

    /** A bucket of a series: key, label and (months only) its days within the period. */
    record Bucket(String key, String label, LocalDate firstDay, LocalDate lastDay) {}

    // ---- values ----

    /** {@code amr.cultures}: every culture, REJECTED included, with the count per category. */
    static AmrValue cultures(List<CultureRow> rows) {
        Map<String, Long> byCategory = new LinkedHashMap<>();
        CATEGORIES.forEach(category -> byCategory.put(category, 0L));
        long total = 0;
        for (CultureRow row : rows) {
            byCategory.merge(row.category(), row.n(), Long::sum);
            total += row.n();
        }
        List<CategoryCount> counts = new ArrayList<>();
        byCategory.forEach((category, count) -> counts.add(new CategoryCount(category, count)));
        return AmrValue.ofCultures(total, counts);
    }

    /** {@code amr.positivity}: ORGANISM_ISOLATED out of performed cultures (every category but REJECTED). */
    static AmrValue positivity(List<CultureRow> rows) {
        long performed = 0;
        long positive = 0;
        for (CultureRow row : rows) {
            if (row.category().equals(REJECTED)) {
                continue;
            }
            performed += row.n();
            if (row.category().equals(ORGANISM_ISOLATED)) {
                positive += row.n();
            }
        }
        return AmrValue.ofRate(Rate.of(positive, performed));
    }

    /** {@code amr.contamination}: CONTAMINATED out of performed blood cultures. */
    static AmrValue contamination(List<CultureRow> rows) {
        long performed = 0;
        long contaminated = 0;
        for (CultureRow row : rows) {
            if (!row.specimen().equals(BLOOD) || row.category().equals(REJECTED)) {
                continue;
            }
            performed += row.n();
            if (row.category().equals(CONTAMINATED)) {
                contaminated += row.n();
            }
        }
        return AmrValue.ofRate(Rate.of(contaminated, performed));
    }

    /**
     * {@code amr.priority_resistance}: per priority phenotype, first isolates with it out of the screened first
     * isolates of organisms it applies to in their own form version; the unscreened ones are counted apart.
     *
     * @throws IllegalStateException for a row of a form version without a vocabulary
     */
    static AmrValue priorityResistance(List<IsolateRow> rows, Map<UUID, Vocabulary> vocabularies) {
        List<PhenotypeShare> shares = new ArrayList<>();
        for (String phenotype : PRIORITY_PHENOTYPES) {
            long resistant = 0;
            long screened = 0;
            long notScreened = 0;
            for (IsolateRow row : rows) {
                if (!vocabulary(vocabularies, row).eligible(row.organism(), phenotype)) {
                    continue;
                }
                if (!row.screenComplete()) {
                    notScreened += row.n();
                    continue;
                }
                screened += row.n();
                if (row.phenotypes().contains(phenotype)) {
                    resistant += row.n();
                }
            }
            shares.add(PhenotypeShare.of(phenotype, resistant, screened, notScreened));
        }
        return AmrValue.ofPhenotypes(shares);
    }

    /** {@code amr.top_organisms}: the number of first isolates. */
    static AmrValue firstIsolates(List<IsolateRow> rows) {
        return AmrValue.ofCount(rows.stream().mapToLong(IsolateRow::n).sum());
    }

    /** The value of {@code metric} over the rows. */
    static AmrValue value(
            AmrMetric metric,
            List<CultureRow> cultures,
            List<IsolateRow> isolates,
            Map<UUID, Vocabulary> vocabularies) {
        return switch (metric) {
            case CULTURES -> cultures(cultures);
            case POSITIVITY -> positivity(cultures);
            case CONTAMINATION -> contamination(cultures);
            case PRIORITY_RESISTANCE -> priorityResistance(isolates, vocabularies);
            case TOP_ORGANISMS -> firstIsolates(isolates);
        };
    }

    // ---- series ----

    /**
     * One point per bucket, in the buckets' order, each with the value over its rows. For {@link AmrGrouping#ORGANISM}
     * the buckets come from the rows ({@link #organismBuckets}).
     */
    static List<AmrPoint> series(
            AmrMetric metric,
            AmrGrouping grouping,
            List<Bucket> buckets,
            List<CultureRow> cultures,
            List<IsolateRow> isolates,
            Map<UUID, Vocabulary> vocabularies) {
        Function<CultureRow, String> cultureKey = cultureKey(grouping);
        Function<IsolateRow, String> isolateKey = isolateKey(grouping);
        List<AmrPoint> points = new ArrayList<>();
        for (Bucket bucket : buckets) {
            List<CultureRow> bucketCultures = cultureKey == null
                    ? List.of()
                    : cultures.stream()
                            .filter(row -> bucket.key().equals(cultureKey.apply(row)))
                            .toList();
            List<IsolateRow> bucketIsolates = isolateKey == null
                    ? List.of()
                    : isolates.stream()
                            .filter(row -> bucket.key().equals(isolateKey.apply(row)))
                            .toList();
            points.add(new AmrPoint(
                    bucket.key(),
                    bucket.label(),
                    bucket.firstDay(),
                    bucket.lastDay(),
                    value(metric, bucketCultures, bucketIsolates, vocabularies)));
        }
        return points;
    }

    private static Function<CultureRow, String> cultureKey(AmrGrouping grouping) {
        return switch (grouping) {
            case MONTH -> CultureRow::month;
            case FACILITY -> row -> facilityKey(row.facility());
            case SPECIMEN -> CultureRow::specimen;
            case ORGANISM -> null;
        };
    }

    private static Function<IsolateRow, String> isolateKey(AmrGrouping grouping) {
        return switch (grouping) {
            case MONTH -> IsolateRow::month;
            case FACILITY -> row -> facilityKey(row.facility());
            case SPECIMEN -> null;
            case ORGANISM -> IsolateRow::organism;
        };
    }

    static String facilityKey(String facility) {
        return facility == null ? NO_FACILITY : facility;
    }

    /** Every calendar month the period touches, each clipped to the period. */
    static List<Bucket> monthBuckets(LocalDate firstDay, LocalDate lastDay) {
        List<Bucket> buckets = new ArrayList<>();
        for (YearMonth month = YearMonth.from(firstDay);
                !month.isAfter(YearMonth.from(lastDay));
                month = month.plusMonths(1)) {
            LocalDate first = month.atDay(1).isBefore(firstDay) ? firstDay : month.atDay(1);
            LocalDate last = month.atEndOfMonth().isAfter(lastDay) ? lastDay : month.atEndOfMonth();
            buckets.add(new Bucket(month.toString(), null, first, last));
        }
        return buckets;
    }

    /** The specimen groups, always all three. */
    static List<Bucket> specimenBuckets() {
        List<Bucket> buckets = new ArrayList<>();
        SPECIMENS.forEach((code, label) -> buckets.add(new Bucket(code, label, null, null)));
        return buckets;
    }

    /**
     * The facility buckets: with a filter, that facility alone; otherwise every active facility (zero or not), then
     * every inactive or unlisted facility with data, then {@link #NO_FACILITY} if any row names no facility. Ordered as
     * {@code facilities} (by name), so the buckets cover every row and their figures sum to the national ones.
     *
     * @param facilities every facility, active and inactive, ordered by name
     * @param filter the filtered facility, or null
     * @param keysWithData facility keys ({@link #facilityKey}) of the rows
     */
    static List<Bucket> facilityBuckets(List<Facility> facilities, Facility filter, Set<String> keysWithData) {
        if (filter != null) {
            return List.of(new Bucket(filter.code(), filter.name(), null, null));
        }
        List<Bucket> buckets = new ArrayList<>();
        Set<String> listed = new LinkedHashSet<>();
        for (Facility facility : facilities) {
            listed.add(facility.code());
            if (facility.active() || keysWithData.contains(facility.code())) {
                buckets.add(new Bucket(facility.code(), facility.name(), null, null));
            }
        }
        for (String key : new TreeSet<>(keysWithData)) {
            if (!listed.contains(key) && !key.equals(NO_FACILITY)) {
                buckets.add(new Bucket(key, key, null, null));
            }
        }
        if (keysWithData.contains(NO_FACILITY)) {
            buckets.add(new Bucket(NO_FACILITY, NO_FACILITY_LABEL, null, null));
        }
        return buckets;
    }

    /**
     * One bucket per organism with at least one first isolate, by count (highest first), then name, then code; the
     * name is the organism's label in the newest form version that lists it.
     */
    static List<Bucket> organismBuckets(List<IsolateRow> rows, Map<UUID, Vocabulary> vocabularies) {
        Map<String, Long> counts = new HashMap<>();
        rows.forEach(row -> counts.merge(row.organism(), row.n(), Long::sum));
        Map<String, String> labels = new HashMap<>();
        vocabularies.values().stream()
                .sorted(Comparator.comparingInt(Vocabulary::version))
                .forEach(vocabulary ->
                        vocabulary.organisms().forEach(organism -> labels.put(organism.code(), organism.label())));
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(entry -> labels.getOrDefault(entry.getKey(), entry.getKey()))
                        .thenComparing(Map.Entry::getKey))
                .map(entry ->
                        new Bucket(entry.getKey(), labels.getOrDefault(entry.getKey(), entry.getKey()), null, null))
                .toList();
    }

    /**
     * {@code amr.organisms} (plan S3b.15) from the rows of {@code AmrMetricsJdbc.organismIsolates}: per organism, the
     * period counts ({@code all} sums {@code firstOverall}; {@code blood}, {@code urine}, {@code other} sum
     * {@code firstInSpecimen} of that group) and one entry per month ({@code all} sums {@code firstInMonth};
     * {@code blood}, {@code urine}, {@code other} sum {@code firstInSpecimenMonth} of that group). Lists every organism
     * with any non-zero field, by {@code total.all} (highest first), then name, then code (the order of
     * {@link #organismBuckets}); {@code total} and each month's total are the organisms' sums, field by field; the top
     * five of each view rank the organisms with a period count above 0 in it the same way. The name is the organism's
     * label in the newest form version that lists it, or its code.
     *
     * @param monthBuckets the period's months ({@link #monthBuckets})
     * @throws IllegalStateException for a row whose month is not one of {@code monthBuckets}
     */
    static Organisms organisms(
            List<OrganismIsolateRow> rows, List<Bucket> monthBuckets, Map<UUID, Vocabulary> vocabularies) {
        Map<String, Integer> monthIndex = new HashMap<>();
        for (int i = 0; i < monthBuckets.size(); i++) {
            monthIndex.put(monthBuckets.get(i).key(), i);
        }
        Map<String, SpecimenCounts> totals = new HashMap<>();
        Map<String, SpecimenCounts[]> byMonth = new HashMap<>();
        for (OrganismIsolateRow row : rows) {
            Integer index = monthIndex.get(row.month());
            if (index == null) {
                throw new IllegalStateException("An isolate's month is outside the period.");
            }
            totals.merge(
                    row.organism(),
                    inGroup(row.specimen(), row.firstOverall(), row.firstInSpecimen()),
                    SpecimenCounts::plus);
            SpecimenCounts[] months = byMonth.computeIfAbsent(row.organism(), organism -> {
                SpecimenCounts[] zeros = new SpecimenCounts[monthBuckets.size()];
                Arrays.fill(zeros, SpecimenCounts.ZERO);
                return zeros;
            });
            months[index] = months[index].plus(inGroup(row.specimen(), row.firstInMonth(), row.firstInSpecimenMonth()));
        }

        Map<String, String> labels = organismLabels(vocabularies);
        List<OrganismCounts> organisms = totals.entrySet().stream()
                .map(entry -> new OrganismCounts(
                        entry.getKey(),
                        labels.getOrDefault(entry.getKey(), entry.getKey()),
                        entry.getValue(),
                        List.of(byMonth.get(entry.getKey()))))
                .filter(organism -> organism.total().anyAboveZero()
                        || organism.byMonth().stream().anyMatch(SpecimenCounts::anyAboveZero))
                .sorted(ranked(SpecimenCounts::all))
                .toList();

        SpecimenCounts total = SpecimenCounts.ZERO;
        for (OrganismCounts organism : organisms) {
            total = total.plus(organism.total());
        }
        List<OrganismMonth> months = new ArrayList<>();
        for (int i = 0; i < monthBuckets.size(); i++) {
            SpecimenCounts month = SpecimenCounts.ZERO;
            for (OrganismCounts organism : organisms) {
                month = month.plus(organism.byMonth().get(i));
            }
            Bucket bucket = monthBuckets.get(i);
            months.add(new OrganismMonth(bucket.key(), bucket.firstDay(), bucket.lastDay(), month));
        }
        TopFive topFive = new TopFive(
                topFive(organisms, SpecimenCounts::all),
                topFive(organisms, SpecimenCounts::blood),
                topFive(organisms, SpecimenCounts::urine));
        return new Organisms(total, months, organisms, topFive);
    }

    /** {@code all} in the field {@code all}, {@code inGroup} in the field of the specimen group. */
    private static SpecimenCounts inGroup(String specimen, long all, long inGroup) {
        return switch (specimen) {
            case "BLOOD" -> new SpecimenCounts(all, inGroup, 0, 0);
            case "URINE" -> new SpecimenCounts(all, 0, inGroup, 0);
            case "OTHER" -> new SpecimenCounts(all, 0, 0, inGroup);
            default -> throw new IllegalStateException("Unknown specimen group.");
        };
    }

    /** By the period count of a view (highest first), then name, then code. */
    private static Comparator<OrganismCounts> ranked(ToLongFunction<SpecimenCounts> view) {
        return Comparator.<OrganismCounts>comparingLong(organism -> view.applyAsLong(organism.total()))
                .reversed()
                .thenComparing(OrganismCounts::name)
                .thenComparing(OrganismCounts::code);
    }

    /** The codes of at most {@value #TOP_ORGANISMS_SHOWN} organisms with a period count above 0 in the view. */
    private static List<String> topFive(List<OrganismCounts> organisms, ToLongFunction<SpecimenCounts> view) {
        return organisms.stream()
                .filter(organism -> view.applyAsLong(organism.total()) > 0)
                .sorted(ranked(view))
                .limit(TOP_ORGANISMS_SHOWN)
                .map(OrganismCounts::code)
                .toList();
    }

    /** Each organism's label in the newest form version that lists it. */
    private static Map<String, String> organismLabels(Map<UUID, Vocabulary> vocabularies) {
        Map<String, String> labels = new HashMap<>();
        vocabularies.values().stream()
                .sorted(Comparator.comparingInt(Vocabulary::version))
                .forEach(vocabulary ->
                        vocabulary.organisms().forEach(organism -> labels.put(organism.code(), organism.label())));
        return labels;
    }

    // ---- antibiogram (plan S3b.13) ----

    /**
     * First isolates and letters of one (form version, organism, specimen group), and of one antibiotic too, from the
     * grouping-sets statement {@code AmrMetricsJdbc.ANTIBIOGRAM}: first isolates already deduplicated nationally and
     * filtered by facility. On a total row ({@code isolateTotal}) {@code firstIsolates} counts the first isolates, with
     * or without letters, and the letter counts are 0; on an antibiotic row the letter counts are that antibiotic's S,
     * I and R (one letter per isolate and antibiotic) and {@code firstIsolates} is 0.
     *
     * @param specimen specimen group: {@code BLOOD}, {@code URINE} or {@code OTHER}
     * @param antibioticCode the antibiotic, null exactly on a total row
     */
    record AntibiogramRow(
            UUID formSchemaId,
            String organismCode,
            String specimen,
            String antibioticCode,
            boolean isolateTotal,
            long firstIsolates,
            long susceptible,
            long intermediate,
            long resistant) {

        AntibiogramRow {
            Objects.requireNonNull(formSchemaId, "formSchemaId");
            Objects.requireNonNull(organismCode, "organismCode");
            if (!SPECIMENS.containsKey(Objects.requireNonNull(specimen, "specimen"))) {
                throw new IllegalArgumentException("specimen must be a specimen group");
            }
            if ((antibioticCode == null) != isolateTotal) {
                throw new IllegalArgumentException("an antibiotic exactly on the rows that are not totals");
            }
            if (firstIsolates < 0 || susceptible < 0 || intermediate < 0 || resistant < 0) {
                throw new IllegalArgumentException("counts must be non-negative");
            }
            if (isolateTotal ? susceptible + intermediate + resistant != 0 : firstIsolates != 0) {
                throw new IllegalArgumentException(
                        "first isolates on total rows only, letters on antibiotic rows only");
            }
        }
    }

    /**
     * The figures of {@code amr.antibiogram}: the parts of {@link AmrAntibiogramResponse} that do not describe the
     * request.
     */
    record Antibiogram(
            int minimumTested,
            String breakpoints,
            String awareEdition,
            boolean illustrativePanel,
            long unpanelledFirstIsolates,
            long excludedNonUrine,
            List<AmrAntibiogramPanel> panels) {

        Antibiogram {
            Objects.requireNonNull(awareEdition, "awareEdition");
            panels = List.copyOf(panels);
        }
    }

    static final String URINE = "URINE";

    /**
     * {@code amr.antibiogram} (plan S3b.13, "The metric", steps 4 to 8) from the rows of
     * {@code AmrMetricsJdbc.antibiogram}:
     *
     * <ul>
     *   <li><b>Panels</b> are those of the current form version (the newest of {@code vocabularies}; the department
     *       file must reference the newest), every one in its order, even without organisms.
     *   <li><b>Rows:</b> the organisms of each panel's group in the current version's organism order (never sorted by
     *       a figure), each with at least one first isolate; {@code firstIsolates} sums the total rows over specimen
     *       groups and form versions (each first isolate has one of each). An organism whose group has no panel in the
     *       current version (or that the current version does not list) is counted in {@code unpanelledFirstIsolates}
     *       instead.
     *   <li><b>Columns:</b> the panel's antibiotics in the form's order, then every antibiotic with a letter recorded
     *       for one of the listed organisms (under an older version) that is no longer on the panel, in the reference
     *       list's order. Names and AWaRe groups always come from the reference list by code, never from a form
     *       version's titles.
     *   <li><b>Urine only:</b> a letter for an antibiotic recorded for urine isolates only (in the current version or
     *       in any older one) counts only on a urine first isolate; on any other it counts in neither {@code tested}
     *       nor S, I or R, and is counted in {@code excludedNonUrine}.
     *   <li><b>Cells:</b> {@code NOT_ON_PANEL} when the current version excludes the antibiotic for the organism (any
     *       letters recorded under an older version are reported as counts, never as a share); otherwise
     *       {@code NO_RESULTS} with nothing tested; {@code TOO_FEW_ISOLATES} below {@link #MIN_ISOLATES} tested (no
     *       share); otherwise {@code PERCENT} with {@code susceptible / tested} at full precision. S only counts as
     *       susceptible; I and R are tested but not susceptible. No interval.
     * </ul>
     *
     * @param vocabularies every stored version of the department's culture form
     * @param antibiotics the antibiotic reference list (names, AWaRe groups, the fixed order)
     * @throws IllegalStateException without a form version, with two newest versions, for a row of a version without
     *     a vocabulary, or for an antibiotic code missing from the reference list
     */
    static Antibiogram antibiogram(
            List<AntibiogramRow> rows, Map<UUID, Vocabulary> vocabularies, Antibiotics antibiotics) {
        Vocabulary current = currentVocabulary(vocabularies);
        AntibioticPanels currentPanels = current.antibioticPanels();
        List<Antibiotic> reference = antibiotics.list();
        Map<String, Integer> referenceOrder = new HashMap<>();
        Map<String, Antibiotic> byCode = new HashMap<>();
        for (int i = 0; i < reference.size(); i++) {
            referenceOrder.put(reference.get(i).code(), i);
            byCode.put(reference.get(i).code(), reference.get(i));
        }
        Set<String> urineOnly = new HashSet<>();
        vocabularies
                .values()
                .forEach(vocabulary ->
                        urineOnly.addAll(vocabulary.antibioticPanels().urineOnly()));

        Map<String, Long> firstIsolates = new HashMap<>();
        Map<String, Map<String, long[]>> letters = new HashMap<>();
        Map<String, Set<String>> recorded = new HashMap<>();
        long excludedNonUrine = 0;
        for (AntibiogramRow row : rows) {
            vocabulary(vocabularies, row.formSchemaId());
            if (row.isolateTotal()) {
                firstIsolates.merge(row.organismCode(), row.firstIsolates(), Long::sum);
                continue;
            }
            String code = row.antibioticCode();
            if (!byCode.containsKey(code)) {
                throw new IllegalStateException("A susceptibility result names an antibiotic missing from the list.");
            }
            recorded.computeIfAbsent(row.organismCode(), organism -> new HashSet<>())
                    .add(code);
            if (urineOnly.contains(code) && !row.specimen().equals(URINE)) {
                excludedNonUrine += row.susceptible() + row.intermediate() + row.resistant();
                continue;
            }
            long[] counts = letters.computeIfAbsent(row.organismCode(), organism -> new HashMap<>())
                    .computeIfAbsent(code, antibiotic -> new long[3]);
            counts[0] += row.susceptible();
            counts[1] += row.intermediate();
            counts[2] += row.resistant();
        }

        long unpanelled = 0;
        for (Map.Entry<String, Long> entry : firstIsolates.entrySet()) {
            boolean panelled = current.organism(entry.getKey())
                    .flatMap(organism -> currentPanels.panel(organism.group()))
                    .isPresent();
            if (!panelled) {
                unpanelled += entry.getValue();
            }
        }

        List<AmrAntibiogramPanel> panels = new ArrayList<>();
        for (Panel panel : currentPanels.panels()) {
            List<Organism> members = current.organisms().stream()
                    .filter(organism -> organism.group().equals(panel.group()))
                    .filter(organism -> firstIsolates.getOrDefault(organism.code(), 0L) > 0)
                    .toList();
            List<String> columns = new ArrayList<>(panel.antibiotics());
            members.stream()
                    .flatMap(organism -> recorded.getOrDefault(organism.code(), Set.of()).stream())
                    .filter(code -> !panel.antibiotics().contains(code))
                    .distinct()
                    .sorted(Comparator.comparingInt(referenceOrder::get))
                    .forEach(columns::add);
            List<AmrAntibiogramAntibiotic> antibioticColumns = columns.stream()
                    .map(code -> {
                        Antibiotic antibiotic = byCode.get(code);
                        if (antibiotic == null) {
                            throw new IllegalStateException("A panel names an antibiotic missing from the list.");
                        }
                        return new AmrAntibiogramAntibiotic(
                                code, antibiotic.name(), antibiotic.awareGroup(), urineOnly.contains(code));
                    })
                    .toList();
            List<AmrAntibiogramRow> organismRows = new ArrayList<>();
            for (Organism organism : members) {
                Map<String, long[]> organismLetters = letters.getOrDefault(organism.code(), Map.of());
                List<AmrAntibiogramCell> cells = new ArrayList<>();
                for (String code : columns) {
                    cells.add(cell(
                            code,
                            organismLetters.getOrDefault(code, new long[3]),
                            currentPanels.excluded(organism.code(), code)));
                }
                organismRows.add(new AmrAntibiogramRow(
                        organism.code(), organism.label(), firstIsolates.get(organism.code()), cells));
            }
            List<AmrAntibiogramLabelPart> parts = panel.label().stream()
                    .map(run -> new AmrAntibiogramLabelPart(run.text(), run.italic()))
                    .toList();
            panels.add(
                    new AmrAntibiogramPanel(panel.group(), panel.labelText(), parts, antibioticColumns, organismRows));
        }
        return new Antibiogram(
                MIN_ISOLATES,
                currentPanels.breakpoints(),
                antibiotics.awareEdition(),
                currentPanels.illustrative(),
                unpanelled,
                excludedNonUrine,
                panels);
    }

    /** One cell from its S, I and R counts; {@code excluded} when the current version excludes the pair. */
    private static AmrAntibiogramCell cell(String antibiotic, long[] counts, boolean excluded) {
        long tested = counts[0] + counts[1] + counts[2];
        String state;
        Double share = null;
        if (excluded) {
            state = AmrAntibiogramResponse.NOT_ON_PANEL;
        } else if (tested == 0) {
            state = AmrAntibiogramResponse.NO_RESULTS;
        } else if (tested < MIN_ISOLATES) {
            state = AmrAntibiogramResponse.TOO_FEW_ISOLATES;
        } else {
            state = AmrAntibiogramResponse.PERCENT;
            share = (double) counts[0] / tested;
        }
        return new AmrAntibiogramCell(antibiotic, state, tested, counts[0], counts[1], counts[2], share);
    }

    /** The newest form version, which the department file references (the loader refuses any other). */
    private static Vocabulary currentVocabulary(Map<UUID, Vocabulary> vocabularies) {
        int newest = vocabularies.values().stream()
                .mapToInt(Vocabulary::version)
                .max()
                .orElseThrow(() -> new IllegalStateException("No culture form version."));
        List<Vocabulary> current = vocabularies.values().stream()
                .filter(vocabulary -> vocabulary.version() == newest)
                .toList();
        if (current.size() != 1) {
            throw new IllegalStateException("More than one current culture form version.");
        }
        return current.get(0);
    }

    private static Vocabulary vocabulary(Map<UUID, Vocabulary> vocabularies, UUID formSchemaId) {
        Vocabulary vocabulary = vocabularies.get(formSchemaId);
        if (vocabulary == null) {
            throw new IllegalStateException("An isolate's form version has no isolate vocabulary.");
        }
        return vocabulary;
    }

    private static Vocabulary vocabulary(Map<UUID, Vocabulary> vocabularies, IsolateRow row) {
        Vocabulary vocabulary = vocabularies.get(row.formSchemaId());
        if (vocabulary == null) {
            throw new IllegalStateException("An isolate's form version has no isolate vocabulary.");
        }
        return vocabulary;
    }

    private static Map<String, String> orderedMap(String... keysAndValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return Collections.unmodifiableMap(map);
    }
}
