package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/v1/results} (plan step S1.8): filters by test, received time and status, pagination (at most 200
 * per page) and sorting by received time; keyset paging with {@code cursor} (plan M1.10). Each test works in its own
 * day from 1 June 2025, and the SQL fixture rows of the cursor tests in their own days of 2020, so rows other tests
 * created do not interfere.
 */
class ResultsListIT extends SamplesAndResultsApiSupport {

    /**
     * Next free day for a test window. The days start on 1 June 2025 (M1.10; they started on 1 January before): no
     * other test receives samples from June 2025, while {@code RollupServiceIT} writes Haem/Chem results on days from
     * 10 January to 3 February 2025, which this class's growing number of tests would otherwise reach.
     */
    private static final AtomicInteger WINDOWS = new AtomicInteger();

    private Instant start;
    private Instant end;
    private final List<String> glucoseIds = new ArrayList<>();
    private String wbcId;

    /** Three Haem/Chem samples received one hour apart: glucose on each, WBC on the second. */
    @BeforeEach
    void threeSamplesInAPrivateWindow() throws Exception {
        // A whole day of 2025 per test, never shared: the windows are disjoint and the same on every run.
        start = Instant.parse("2025-06-01T08:00:00Z").plus(WINDOWS.getAndIncrement(), ChronoUnit.DAYS);
        end = start.plus(3, ChronoUnit.HOURS);
        for (int i = 0; i < 3; i++) {
            Map<String, Object> sample = sampleBody("haem-chem");
            sample.put("receivedAt", start.plus(i, ChronoUnit.HOURS).toString());
            sample.remove("collectedAt");
            String accession =
                    registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();
            glucoseIds.add(
                    enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0)))
                            .get("id")
                            .asString());
            if (i == 1) {
                wbcId = enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "wbc", 1, Map.of("value", 6.8)))
                        .get("id")
                        .asString();
            }
        }
    }

    @Test
    void theWindowListsEveryResultNewestReceivedFirst() throws Exception {
        JsonNode page = list("department=haem-chem&from=" + encode(start) + "&to=" + encode(end));

        assertThat(ids(page)).hasSize(4).containsAll(glucoseIds).contains(wbcId);
        assertThat(ids(page).get(0)).isIn(glucoseIds.get(2));
        assertThat(ids(page).get(3)).isEqualTo(glucoseIds.get(0));
        assertThat(receivedTimes(page)).isSortedAccordingTo((a, b) -> b.compareTo(a));
        assertThat(page.get("totalItems").asLong()).isEqualTo(4);
        assertThat(page.get("size").asInt()).isEqualTo(50);
        assertNoOffsetFields(page);
    }

    @Test
    void filtersByTest() throws Exception {
        String window = "department=haem-chem&from=" + encode(start) + "&to=" + encode(end);

        assertThat(ids(list(window + "&test=glucose"))).containsExactlyInAnyOrderElementsOf(glucoseIds);
        assertThat(ids(list(window + "&test=wbc"))).containsExactly(wbcId);
        assertThat(ids(list(window + "&test=creatinine"))).isEmpty();
    }

    @Test
    void filtersByReceivedTimeWithAnInclusiveStartAndAnExclusiveEnd() throws Exception {
        Instant second = start.plus(1, ChronoUnit.HOURS);
        Instant third = start.plus(2, ChronoUnit.HOURS);

        JsonNode middle = list("department=haem-chem&test=glucose&from=" + encode(second) + "&to=" + encode(third));

        assertThat(ids(middle)).containsExactly(glucoseIds.get(1));
    }

    @Test
    void filtersByStatus() throws Exception {
        String window = "department=haem-chem&from=" + encode(start) + "&to=" + encode(end);

        assertThat(ids(list(window + "&status=ENTERED"))).hasSize(4);
        assertThat(ids(list(window + "&status=VERIFIED"))).isEmpty();
    }

    /** M1.19: paging by cursor replaces paging by number here (the first page, then its next cursor). */
    @Test
    void pagesByCursorAndSortsAscending() throws Exception {
        String window = "department=haem-chem&test=glucose&from=" + encode(start) + "&to=" + encode(end)
                + "&sort=receivedAt,asc&size=2";

        JsonNode first = list(window);
        JsonNode second = list(window + "&cursor=" + first.get("nextCursor").asString());

        assertThat(ids(first)).containsExactly(glucoseIds.get(0), glucoseIds.get(1));
        assertThat(ids(second)).containsExactly(glucoseIds.get(2));
        assertThat(first.get("totalItems").asLong()).isEqualTo(3);
        assertThat(second.get("totalItems").asLong()).isEqualTo(3);
        assertThat(first.get("previousCursor").isNull()).isTrue();
        assertThat(second.get("nextCursor").isNull()).isTrue();
        assertNoOffsetFields(first);
        assertNoOffsetFields(second);
    }

    @Test
    void invalidParametersAreFieldErrors() throws Exception {
        MvcResult result = getAs(
                HAEM_CHEM_ENTRY,
                RESULTS + "?department=haem-chem&size=201&" + OffsetPagingRejection.NEGATIVE_PAGE
                        + "&from=yesterday&sort=name&status=DONE");

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        List<String> fields = new ArrayList<>();
        json(result)
                .get("errors")
                .forEach(error -> fields.add(error.get("field").asString()));
        // M1.19: the removed page number is reported beside the other invalid fields, with its own refusal.
        assertThat(fields).containsExactlyInAnyOrder("size", OffsetPagingRejection.PARAMETER, "from", "sort", "status");
        json(result).get("errors").forEach(error -> {
            if (error.get("field").asString().equals(OffsetPagingRejection.PARAMETER)) {
                assertThat(error.get("message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
            }
        });
        assertThat(result.getResponse().getContentAsString()).doesNotContain("yesterday");

        MvcResult noDepartment = getAs(HAEM_CHEM_ENTRY, RESULTS);
        assertThat(noDepartment.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noDepartment).at("/errors/0/field").asString()).isEqualTo("department");

        MvcResult reversed =
                getAs(HAEM_CHEM_ENTRY, RESULTS + "?department=haem-chem&from=" + encode(end) + "&to=" + encode(start));
        assertThat(reversed.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(reversed).at("/errors/0/field").asString()).isEqualTo("to");
    }

    @Test
    void sizeTwoHundredIsAllowed() throws Exception {
        assertThat(list("department=haem-chem&size=200").get("size").asInt()).isEqualTo(200);
    }

    @Test
    void anUnknownTestIsNotFound() throws Exception {
        assertThat(getAs(HAEM_CHEM_ENTRY, RESULTS + "?department=haem-chem&test=dengue_ns1")
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
    }

    @Test
    void listItemsCarryTheSameFieldsAsASingleResult() throws Exception {
        JsonNode page = list("department=haem-chem&test=wbc&from=" + encode(start) + "&to=" + encode(end));

        assertThat(page.get("items").get(0)).isEqualTo(json(getAs(HAEM_CHEM_HEAD, RESULTS + "/" + wbcId)));
    }

    // ---- keyset paging (plan M1.10) ----

    @Test
    void aCursorWalkForwardAndBackOver130RowsGivesEveryRowOnceAndInOrder() throws Exception {
        Instant day = fixtureDay();
        FixtureTest test = fixtureTest(HAEM_CHEM);
        UUID patient = fixturePatient();
        for (int i = 0; i < 130; i++) {
            fixtureResult(HAEM_CHEM, test, patient, day.plus(3L * i, ChronoUnit.MINUTES));
        }
        String window = "department=haem-chem&from=" + encode(day) + "&to=" + encode(day.plus(1, ChronoUnit.DAYS));

        for (boolean ascending : List.of(false, true)) {
            String query = window + "&size=50" + (ascending ? "&sort=receivedAt,asc" : "");
            List<String> expected = expectedIds(HAEM_CHEM, day, day.plus(1, ChronoUnit.DAYS), ascending);
            assertThat(expected).hasSize(130);

            List<JsonNode> forward = walkForward(query);
            assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(forward)).as("forward, ascending=%s", ascending).isEqualTo(expected);
            assertEnds(forward);
            forward.forEach(page -> {
                assertThat(page.get("totalItems").asLong()).isEqualTo(130);
                assertThat(page.get("size").asInt()).isEqualTo(50);
            });

            List<JsonNode> backward = walkBackward(query, forward.getLast());
            assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(backward)).as("backward, ascending=%s", ascending).isEqualTo(expected);
            assertEnds(backward);
        }
    }

    @Test
    void sixtyRowsWithOneReceivedTimePageByTheIdWithoutGapsOrRepeats() throws Exception {
        Instant day = fixtureDay();
        Instant same = day.plus(90, ChronoUnit.MINUTES);
        FixtureTest test = fixtureTest(HAEM_CHEM);
        UUID patient = fixturePatient();
        for (int i = 0; i < 60; i++) {
            fixtureResult(HAEM_CHEM, test, patient, same);
        }
        String window = "department=haem-chem&from=" + encode(day) + "&to=" + encode(day.plus(1, ChronoUnit.DAYS));

        for (boolean ascending : List.of(false, true)) {
            String query = window + "&size=7" + (ascending ? "&sort=receivedAt,asc" : "");
            List<String> expected = expectedIds(HAEM_CHEM, day, day.plus(1, ChronoUnit.DAYS), ascending);
            assertThat(expected).hasSize(60);

            List<JsonNode> forward = walkForward(query);
            assertThat(forward).hasSize(9);
            assertThat(allIds(forward)).as("forward, ascending=%s", ascending).isEqualTo(expected);
            assertEnds(forward);

            List<JsonNode> backward = walkBackward(query, forward.getLast());
            assertThat(allIds(backward)).as("backward, ascending=%s", ascending).isEqualTo(expected);
            assertEnds(backward);
        }
    }

    @Test
    void theFiltersAndTheDepartmentHoldOnEveryCursorPage() throws Exception {
        FilterWindow window = filterWindow();
        String query = "department=haem-chem&test=glucose&status=ENTERED&from=" + encode(window.from()) + "&to="
                + encode(window.to()) + "&size=2";
        List<String> expected = List.of(
                window.glucose().get(4),
                window.glucose().get(3),
                window.glucose().get(1),
                window.glucose().get(0));

        for (boolean ascending : List.of(false, true)) {
            String sorted = query + (ascending ? "&sort=receivedAt,asc" : "");
            List<String> inOrder = ascending ? expected.reversed() : expected;

            List<JsonNode> forward = walkForward(sorted);
            List<JsonNode> backward = walkBackward(sorted, forward.getLast());

            assertThat(allIds(forward)).as("forward, ascending=%s", ascending).isEqualTo(inOrder);
            assertThat(allIds(backward)).as("backward, ascending=%s", ascending).isEqualTo(inOrder);
            for (JsonNode page : concat(forward, backward)) {
                assertThat(page.get("totalItems").asLong()).isEqualTo(4);
                page.get("items").forEach(item -> {
                    assertThat(item.get("department").asString()).isEqualTo("haem-chem");
                    assertThat(item.get("test").asString()).isEqualTo("glucose");
                    assertThat(item.get("status").asString()).isEqualTo("ENTERED");
                    Instant received = Instant.parse(item.get("receivedAt").asString());
                    assertThat(received).isBetween(window.from(), window.to().minusNanos(1));
                });
            }
        }
    }

    @Test
    void aCursorReplayedUnderAnotherFilterReturnsOnlyRowsOfTheNewFilter() throws Exception {
        FilterWindow window = filterWindow();
        String range = "department=haem-chem&from=" + encode(window.from()) + "&to=" + encode(window.to());
        // The first page of every test: the two newest samples' glucose and WBC, and one more row.
        JsonNode first = list(range + "&size=3");
        String cursor = first.get("nextCursor").asString();
        KeysetCursor position = KeysetCursor.decode(cursor);

        JsonNode wbc = list(range + "&size=50&test=wbc&cursor=" + cursor);
        JsonNode verified = list(range + "&size=50&status=VERIFIED&cursor=" + cursor);

        assertThat(ids(wbc)).isEqualTo(expectedAfter(window, "wbc", null, position));
        assertThat(ids(wbc)).isNotEmpty().doesNotContainAnyElementsOf(ids(first));
        wbc.get("items").forEach(item -> assertThat(item.get("test").asString()).isEqualTo("wbc"));
        assertThat(ids(verified)).isEqualTo(expectedAfter(window, null, "VERIFIED", position));
        assertThat(ids(verified)).containsExactly(window.glucose().get(2));
        // Every filter applies to the count as well; the cursor does not.
        assertThat(wbc.get("totalItems").asLong()).isEqualTo(5);
        assertThat(verified.get("totalItems").asLong()).isEqualTo(1);
    }

    @Test
    void aForgedCursorIntoAnotherDepartmentsRowsReturnsOnlyTheCallersRows() throws Exception {
        FilterWindow window = filterWindow();
        String range = "&from=" + encode(window.from()) + "&to=" + encode(window.to()) + "&size=50";
        UUID serologyRow = window.serology().get(2);
        Instant serologyTime = receivedAt(serologyRow);

        for (KeysetCursor forged : List.of(
                KeysetCursor.after(serologyTime, serologyRow), KeysetCursor.before(serologyTime, serologyRow))) {
            JsonNode page = list("department=haem-chem" + range + "&cursor=" + forged.encode());

            assertThat(ids(page)).isNotEmpty().doesNotContainAnyElementsOf(strings(window.serology()));
            page.get("items")
                    .forEach(item ->
                            assertThat(item.get("department").asString()).isEqualTo("haem-chem"));
            assertThat(ids(page)).isEqualTo(expectedAfterOrBefore(window, HAEM_CHEM, forged));
        }

        // The other way round: a Serology reader positioned on a Haem/Chem row still reads only Serology rows.
        UUID haemChemRow = UUID.fromString(window.glucose().get(2));
        KeysetCursor intoHaemChem = KeysetCursor.after(receivedAt(haemChemRow), haemChemRow);
        MvcResult serologyPage =
                getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology" + range + "&cursor=" + intoHaemChem.encode());
        assertThat(serologyPage.getResponse().getStatus()).isEqualTo(200);
        JsonNode serology = json(serologyPage);
        assertThat(ids(serology)).isEqualTo(expectedAfterOrBefore(window, SEROLOGY, intoHaemChem));
        serology.get("items")
                .forEach(item -> assertThat(item.get("department").asString()).isEqualTo("serology"));
        assertThat(ids(serology)).doesNotContainAnyElementsOf(window.glucose());
    }

    /**
     * M1.19: the page number is gone. Every form of it is refused with one field error and the fixed message, alone,
     * beside valid filters and beside a valid cursor; the same request without it is answered.
     */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() throws Exception {
        String window = "department=haem-chem&test=glucose&from=" + encode(start) + "&to=" + encode(end) + "&size=2";
        String cursor = list(window).get("nextCursor").asString();

        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            assertOffsetPageRefused(HAEM_CHEM_ENTRY, RESULTS + "?department=haem-chem&" + obsolete);
            assertOffsetPageRefused(HAEM_CHEM_ENTRY, RESULTS + "?" + window + "&" + obsolete);
            assertOffsetPageRefused(HAEM_CHEM_ENTRY, RESULTS + "?" + window + "&cursor=" + cursor + "&" + obsolete);
        }
        assertThat(ids(list(window + "&cursor=" + cursor))).containsExactly(glucoseIds.get(0));
    }

    /**
     * Privacy note N1 on M1.19, the order of checks. The page number is refused while the query is parsed in the
     * controller, before the department is looked up, so a reader who holds {@code RESULT_READ} in Serology only gets,
     * for Haem/Chem's list, the very same 400 as a Haem/Chem reader: the whole body compared (the answer carries a fixed,
     * path-free {@code instance} and no time, so no field differs per request and none is removed before the
     * comparison). The refusal therefore says nothing about the department. Without the page number the same reader is
     * refused that department with 404, so the department check is real and simply comes later.
     */
    @Test
    void theRefusalOfTheRemovedPageNumberIsTheSameForAnotherDepartmentsList() throws Exception {
        String serologyOnly = testUser("results.serology.", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
        assertThat(accessContextOf(serologyOnly).canSeeDepartment(HAEM_CHEM)).isFalse();
        assertThat(getAs(serologyOnly, RESULTS + "?department=haem-chem")
                        .getResponse()
                        .getStatus())
                .as("without the page number, another department's list")
                .isEqualTo(404);

        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            String path = RESULTS + "?department=haem-chem&" + obsolete;
            assertOffsetPageRefused(serologyOnly, path);
            assertOffsetPageRefused(HAEM_CHEM_ENTRY, path);
            assertThat(getAs(serologyOnly, path).getResponse().getContentAsString())
                    .as("the same body for a reader of another department")
                    .isEqualTo(getAs(HAEM_CHEM_ENTRY, path).getResponse().getContentAsString());
        }
    }

    /**
     * Privacy note N1 on M1.19: the coarse gate ({@code @PreAuthorize}, {@code RESULT_READ}) runs before the method that
     * parses the query, so a signed-in user without {@code RESULT_READ} anywhere (here a QC reader only) is refused with
     * 403 whatever page number is sent, and the 403 does not repeat the value.
     */
    @Test
    void withoutResultReadTheCoarseGateRefusesBeforeThePageNumberIsRead() throws Exception {
        String noResultRead = testUser("results.noread.", Map.of(HAEM_CHEM, List.of(QC_READER_ROLE)));
        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            MvcResult refused = getAs(noResultRead, RESULTS + "?department=haem-chem&" + obsolete);
            assertThat(refused.getResponse().getStatus()).as("no RESULT_READ").isEqualTo(403);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(refused.getResponse().getContentAsString())
                    .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                    .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
        }
    }

    /** Privacy note N1 on M1.19: without a token the answer is 401 from the security chain, never the 400. */
    @Test
    void withoutATokenTheAnswerIs401NotTheRefusal() throws Exception {
        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            MvcResult anonymous = mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                    RESULTS + "?department=haem-chem&" + obsolete))
                    .andReturn();
            assertThat(anonymous.getResponse().getStatus()).as("no token").isEqualTo(401);
            assertThat(anonymous.getResponse().getContentAsString())
                    .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                    .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
        }
    }

    @Test
    void aCursorBeyondTheLastRowGivesAnEmptyPageWithNoCursors() throws Exception {
        String window = "department=haem-chem&test=glucose&from=" + encode(start) + "&to=" + encode(end);
        UUID oldest = UUID.fromString(glucoseIds.get(0));

        JsonNode page = list(window + "&cursor="
                + KeysetCursor.after(receivedAt(oldest), oldest).encode());

        assertThat(page.get("items").isEmpty()).isTrue();
        assertThat(page.get("nextCursor").isNull()).isTrue();
        assertThat(page.get("previousCursor").isNull()).isTrue();
        assertThat(page.get("totalItems").asLong()).isEqualTo(3);
        assertNoOffsetFields(page);
    }

    @Test
    void aMalformedCursorOrACursorWithAPageIsAFieldErrorThatEchoesNothing() throws Exception {
        String forged = "P-7F3K9Q";
        MvcResult malformed = getAs(HAEM_CHEM_ENTRY, RESULTS + "?department=haem-chem&cursor=" + forged);
        String cursor =
                KeysetCursor.after(start, UUID.fromString(glucoseIds.get(0))).encode();
        MvcResult withPage = getAs(
                HAEM_CHEM_ENTRY,
                RESULTS + "?department=haem-chem&" + OffsetPagingRejection.FIRST_PAGE + "&cursor=" + cursor);

        assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
        assertThat(malformed.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(malformed).at("/errors/0/field").asString()).isEqualTo("cursor");
        assertThat(json(malformed).at("/errors/0/message").asString()).isEqualTo(KeysetCursor.INVALID_MESSAGE);
        assertThat(json(malformed).get("errors")).hasSize(1);
        assertThat(malformed.getResponse().getContentAsString()).doesNotContain(forged);
        assertThat(withPage.getResponse().getStatus()).isEqualTo(400);
        // M1.19: the page number is refused as removed (it was refused as "not together with cursor" before).
        assertThat(json(withPage).at("/errors/0/field").asString()).isEqualTo(OffsetPagingRejection.PARAMETER);
        assertThat(json(withPage).at("/errors/0/message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
        assertThat(json(withPage).get("errors")).hasSize(1);
        assertThat(withPage.getResponse().getContentAsString()).doesNotContain(cursor);
    }

    // ---- keyset paging: extreme times, a row outside the cursor's years, changes between pages (M1-U4 follow-ups) --

    /** The earliest and the latest time a cursor can hold ({@code KeysetCursor}: years 1 to 9999, UTC). */
    private static final Instant EARLIEST_CURSOR = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST_CURSOR = Instant.parse("9999-12-31T23:59:59.999999999Z");

    /**
     * Privacy review of M1-U4, note 2: cursors at the extreme times reach PostgreSQL and are answered. Newest first, the
     * rows after the latest time and the rows before the earliest time are all the rows of the window (one full page);
     * oldest first there are none (an empty page). No cursor on any of these pages: there is nothing beyond them.
     */
    @Test
    void cursorsAtTheEarliestAndTheLatestTimeAreAnsweredWithAFullOrAnEmptyPage() throws Exception {
        FiveRows rows = fiveRows();

        for (boolean ascending : List.of(false, true)) {
            String query = rows.window() + "&size=50" + (ascending ? "&sort=receivedAt,asc" : "");
            for (KeysetCursor extreme : List.of(
                    KeysetCursor.after(LATEST_CURSOR, new UUID(-1, -1)),
                    KeysetCursor.before(EARLIEST_CURSOR, new UUID(0, 0)))) {
                JsonNode page = list(query + "&cursor=" + extreme.encode());

                assertThat(ids(page))
                        .as("%s, ascending=%s", extreme.direction(), ascending)
                        .isEqualTo(ascending ? List.of() : rows.newestFirst());
                assertThat(page.get("nextCursor").isNull()).isTrue();
                assertThat(page.get("previousCursor").isNull()).isTrue();
                assertThat(page.get("totalItems").asLong()).isEqualTo(5);
            }
        }
    }

    /**
     * Privacy review of M1-U4, note 1: a row received before year 1 cannot be a cursor's boundary, because a cursor
     * holds years 1 to 9999. Here it is written by SQL; before commit 3a8d41f1 (M1-U5) bounded the received time,
     * registering a sample with a supplied accession number also accepted any received time, so such rows may exist.
     * Its page is still answered (never a 500), with no cursor on that row's side: the list cannot be paged past it by
     * cursor. Since M1.19 there are no page numbers either: a larger page or a narrower range reaches the rows beyond
     * it. A boundary row inside the cursor's years keeps its cursor, and a cursor on it still reads towards the old
     * row.
     */
    @Test
    void aRowReceivedBeforeYearOneIsListedWithNoCursorOnItsSide() throws Exception {
        FixtureTest test = fixtureTest(HAEM_CHEM);
        UUID patient = fixturePatient();
        // 1 June of 1 BC, and noon on 1 January 1600 (after the Gregorian reform, so no calendar conversion of the
        // driver or Hibernate moves it; the conversion of older dates is pinned by the next test): no other test writes
        // rows before 2000.
        UUID ancient = fixtureResult(HAEM_CHEM, test, patient, Instant.parse("0000-06-01T00:00:00Z"));
        UUID early = fixtureResult(HAEM_CHEM, test, patient, Instant.parse("1600-01-01T12:00:00Z"));
        try {
            String range = "department=haem-chem&from=" + encode(Instant.parse("0000-01-01T00:00:00Z")) + "&to="
                    + encode(Instant.parse("1600-01-02T00:00:00Z"));
            String window = range + "&size=1";
            String oldestFirst = window + "&sort=receivedAt,asc";

            String stored = jdbc.sql("SELECT string_agg(received_at::text, ' < ' ORDER BY received_at) FROM result"
                            + " WHERE id IN (:ids)")
                    .param("ids", List.of(ancient, early))
                    .query(String.class)
                    .single();
            JsonNode newest = list(window);
            assertThat(newest.get("totalItems").asLong()).as(stored).isEqualTo(2);
            assertThat(ids(newest)).as(stored).containsExactly(early.toString());
            assertThat(newest.get("previousCursor").isNull()).isTrue();
            JsonNode next = list(window + "&cursor=" + newest.get("nextCursor").asString());
            assertThat(ids(next)).containsExactly(ancient.toString());
            assertThat(next.get("nextCursor").isNull()).as("the last row").isTrue();
            assertThat(next.get("previousCursor").isNull())
                    .as("no cursor before the row of 1 BC")
                    .isTrue();
            // M1.19: no page numbers; a larger page shows both rows (it replaced the second page by number).
            JsonNode both = list(range + "&size=2");
            assertThat(ids(both)).containsExactly(early.toString(), ancient.toString());
            assertThat(both.get("previousCursor").isNull()).isTrue();
            assertThat(both.get("nextCursor").isNull()).isTrue();

            JsonNode oldest = list(oldestFirst);
            assertThat(ids(oldest)).containsExactly(ancient.toString());
            assertThat(oldest.get("nextCursor").isNull())
                    .as("no cursor after the row of 1 BC")
                    .isTrue();
            assertThat(oldest.get("previousCursor").isNull()).isTrue();
            assertThat(oldest.get("totalItems").asLong()).isEqualTo(2);
            assertThat(ids(list(range + "&size=2&sort=receivedAt,asc")))
                    .containsExactly(ancient.toString(), early.toString());
            // The cursor before the 1600 row, oldest first (what its page's previousCursor held when that page was
            // reached by number before M1.19): it reads the row of 1 BC, and no cursor lies beyond that row.
            JsonNode back = list(oldestFirst + "&cursor="
                    + KeysetCursor.before(receivedAt(early), early).encode());
            assertThat(ids(back)).containsExactly(ancient.toString());
            assertThat(back.get("previousCursor").isNull()).isTrue();
            assertThat(back.get("nextCursor").isNull())
                    .as("no cursor after the row of 1 BC")
                    .isTrue();
        } finally {
            // Out of every other test's way: no list of another test ever meets these rows.
            deleteFixtureResults(List.of(ancient, early));
        }
    }

    /**
     * M1-U5 review round 1, finding 3 (Codex): a limit of legacy dates, not of the keyset predicate. For times before
     * the Gregorian reform (15 October 1582) the JDBC driver and Hibernate convert between the Julian and the Gregorian
     * calendar, so a row stored at noon on 1 January of year 1 is read back two days earlier, on 30 December of 1 BC
     * (year 0). That time is outside the cursor's years ({@code KeysetCursor.holds}), so a page whose boundary is that
     * row answers 200 with no cursor on that side; a larger page still reaches the rows beyond it (since M1.19 there
     * are no page numbers). Such a row could also come from a registration with a supplied accession number before
     * M1-U5 bounded the received time.
     */
    @Test
    void aRowStoredOnTheFirstDayOfYearOneIsReadBackInYearZeroAndGetsNoCursorOnItsSide() throws Exception {
        FixtureTest test = fixtureTest(HAEM_CHEM);
        UUID patient = fixturePatient();
        UUID yearOne = fixtureResult(HAEM_CHEM, test, patient, Instant.parse("0001-01-01T12:00:00Z"));
        UUID later = fixtureResult(HAEM_CHEM, test, patient, Instant.parse("1700-01-01T12:00:00Z"));
        try {
            String stored = jdbc.sql("SELECT to_char(received_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS BC')"
                            + " FROM result WHERE id = :id")
                    .param("id", yearOne)
                    .query(String.class)
                    .single();
            assertThat(stored).as("stored on 1 January of year 1").isEqualTo("0001-01-01 12:00:00 AD");
            String range = "department=haem-chem&from=" + encode(Instant.parse("0000-01-01T00:00:00Z")) + "&to="
                    + encode(Instant.parse("1700-01-02T00:00:00Z"));
            String window = range + "&size=1";

            JsonNode newest = list(window);
            assertThat(ids(newest)).containsExactly(later.toString());
            assertThat(newest.get("totalItems").asLong()).isEqualTo(2);
            assertThat(newest.get("nextCursor").isNull())
                    .as("the 1700 row holds a cursor")
                    .isFalse();
            JsonNode next = list(window + "&cursor=" + newest.get("nextCursor").asString());
            assertThat(ids(next)).containsExactly(yearOne.toString());
            assertThat(next.at("/items/0/receivedAt").asString())
                    .as("read back two days earlier, in year 0")
                    .isEqualTo("0000-12-30T12:00:00Z");
            assertThat(next.get("previousCursor").isNull())
                    .as("no cursor before the row read in year 0")
                    .isTrue();
            assertThat(next.get("nextCursor").isNull()).isTrue();

            JsonNode oldest = list(window + "&sort=receivedAt,asc");
            assertThat(ids(oldest)).containsExactly(yearOne.toString());
            assertThat(oldest.get("nextCursor").isNull())
                    .as("no cursor after the row read in year 0")
                    .isTrue();
            // M1.19: no page numbers; a larger page reaches the row beyond it (it replaced the second page by number).
            assertThat(ids(list(range + "&size=2&sort=receivedAt,asc")))
                    .containsExactly(yearOne.toString(), later.toString());
        } finally {
            deleteFixtureResults(List.of(yearOne, later));
        }
    }

    /**
     * Codex review of M1-U4: the boundary row of a cursor is deleted before the next page is asked for. A cursor is a
     * position (a time and an id), not a reference to a row, so the next page is still the rows beyond that position:
     * no row that existed throughout is shown twice or skipped, and the totals count the rows as they are now.
     */
    @Test
    void theBoundaryRowDeletedBetweenPagesLeavesItsPositionValid() throws Exception {
        FiveRows rows = fiveRows();
        String query = rows.window() + "&size=2";
        JsonNode first = list(query);
        assertThat(ids(first)).isEqualTo(rows.newestFirst(4, 3));

        deleteFixtureResults(List.of(rows.at(3)));

        JsonNode second = list(query + "&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(second)).isEqualTo(rows.newestFirst(2, 1));
        assertThat(second.get("totalItems").asLong()).isEqualTo(4);
        assertNoOffsetFields(second);
        JsonNode third = list(query + "&cursor=" + second.get("nextCursor").asString());
        assertThat(ids(third)).isEqualTo(rows.newestFirst(0));
        assertThat(third.get("nextCursor").isNull()).isTrue();
        // Back from the second page: only the newest row is left before it, so that page is the first.
        JsonNode back = list(query + "&cursor=" + second.get("previousCursor").asString());
        assertThat(ids(back)).isEqualTo(rows.newestFirst(4));
        assertThat(back.get("previousCursor").isNull()).isTrue();
        assertThat(back.get("nextCursor").isNull()).isFalse();
    }

    /**
     * Codex review of M1-U4: rows are added on both sides of the boundary between two pages. Going on, the walk shows
     * the row added ahead of it and never the one added behind it (it reads from where it is; a page by number would
     * instead have shown the boundary row again); walking back from the end shows every row, the new ones included,
     * once and in order. Every row that existed throughout is shown exactly once in each direction.
     */
    @Test
    void rowsAddedOnBothSidesOfTheBoundaryBetweenPagesAreNeitherRepeatedNorSkipped() throws Exception {
        FiveRows rows = fiveRows();
        String query = rows.window() + "&size=2";
        JsonNode first = list(query);
        assertThat(ids(first)).isEqualTo(rows.newestFirst(4, 3));

        UUID behind = fixtureResult(
                HAEM_CHEM, rows.test(), rows.patient(), rows.hour(3).plus(30, ChronoUnit.MINUTES));
        UUID ahead = fixtureResult(
                HAEM_CHEM, rows.test(), rows.patient(), rows.hour(2).plus(30, ChronoUnit.MINUTES));

        JsonNode second = list(query + "&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(second)).containsExactly(ahead.toString(), rows.at(2).toString());
        assertThat(second.get("totalItems").asLong()).isEqualTo(7);
        assertNoOffsetFields(second);
        JsonNode third = list(query + "&cursor=" + second.get("nextCursor").asString());
        assertThat(ids(third)).isEqualTo(rows.newestFirst(1, 0));
        assertThat(third.get("nextCursor").isNull()).isTrue();

        List<JsonNode> backward = walkBackward(query, third);
        assertThat(allIds(backward))
                .containsExactly(
                        rows.at(4).toString(),
                        behind.toString(),
                        rows.at(3).toString(),
                        ahead.toString(),
                        rows.at(2).toString(),
                        rows.at(1).toString(),
                        rows.at(0).toString());
        assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(1, 2, 2, 2);
        assertEnds(backward);
    }

    /**
     * Codex review of M1-U4: a cursor sent with another {@code size}. The cursor is only a position, so the next page
     * is the next {@code size} rows from it, with the totals of the filters.
     */
    @Test
    void aChangedSizeOnTheNextPageReadsThatManyRowsFromThePosition() throws Exception {
        FiveRows rows = fiveRows();
        JsonNode first = list(rows.window() + "&size=2");
        assertThat(ids(first)).isEqualTo(rows.newestFirst(4, 3));

        JsonNode second =
                list(rows.window() + "&size=3&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(second)).isEqualTo(rows.newestFirst(2, 1, 0));
        assertThat(second.get("size").asInt()).isEqualTo(3);
        assertThat(second.get("totalItems").asLong()).isEqualTo(5);
        assertNoOffsetFields(second);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        JsonNode back = list(
                rows.window() + "&size=3&cursor=" + second.get("previousCursor").asString());
        assertThat(ids(back)).isEqualTo(rows.newestFirst(4, 3));
        assertThat(back.get("previousCursor").isNull()).isTrue();
        assertThat(back.get("nextCursor").isNull()).isFalse();
    }

    /**
     * Codex review of M1-U4: a cursor replayed under the opposite sort. A cursor holds no sort; "after" and "before"
     * are read in the order of the request. So the newest-first page's next cursor, sent oldest first, gives the rows
     * after its boundary in that order (the newer ones), and its previous cursor the older ones: a position in the
     * new order, never rows of the other order and never a refusal.
     */
    @Test
    void aCursorReplayedUnderTheOppositeSortReadsFromItsPositionInTheNewOrder() throws Exception {
        FiveRows rows = fiveRows();
        String newestFirst = rows.window() + "&size=2";
        String oldestFirst = newestFirst + "&sort=receivedAt,asc";
        JsonNode first = list(newestFirst);
        JsonNode second =
                list(newestFirst + "&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(second)).isEqualTo(rows.newestFirst(2, 1));

        // after (row 3) oldest first: row 4, the only newer row; rows 3 and older lie before it.
        JsonNode after = list(oldestFirst + "&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(after)).containsExactly(rows.at(4).toString());
        assertThat(after.get("nextCursor").isNull()).isTrue();
        assertThat(after.get("previousCursor").isNull()).isFalse();
        // before (row 2) oldest first: rows 0 and 1, the two nearest older rows, oldest first; nothing older.
        JsonNode before =
                list(oldestFirst + "&cursor=" + second.get("previousCursor").asString());
        assertThat(ids(before))
                .containsExactly(rows.at(0).toString(), rows.at(1).toString());
        assertThat(before.get("previousCursor").isNull()).isTrue();
        assertThat(before.get("nextCursor").isNull()).isFalse();
        for (JsonNode page : List.of(after, before)) {
            assertThat(page.get("totalItems").asLong()).isEqualTo(5);
        }
    }

    /**
     * Five SQL fixture results of a test of their own on a fixture day, row {@code i} received at hour {@code i}.
     *
     * @param oldestFirst the result ids, row 0 first
     */
    private record FiveRows(Instant day, FixtureTest test, UUID patient, List<UUID> oldestFirst) {

        String window() {
            return "department=haem-chem&from=" + encode(day) + "&to=" + encode(day.plus(1, ChronoUnit.DAYS));
        }

        Instant hour(int i) {
            return day.plus(i, ChronoUnit.HOURS);
        }

        UUID at(int i) {
            return oldestFirst.get(i);
        }

        /** The ids of the given rows, as strings in the given order (for newest-first pages, rows from 4 down). */
        List<String> newestFirst(int... rows) {
            List<String> ids = new ArrayList<>();
            for (int row : rows) {
                ids.add(at(row).toString());
            }
            return ids;
        }

        List<String> newestFirst() {
            return newestFirst(4, 3, 2, 1, 0);
        }
    }

    private FiveRows fiveRows() {
        Instant day = fixtureDay();
        FixtureTest test = fixtureTest(HAEM_CHEM);
        UUID patient = fixturePatient();
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(fixtureResult(HAEM_CHEM, test, patient, day.plus(i, ChronoUnit.HOURS)));
        }
        return new FiveRows(day, test, patient, ids);
    }

    /** Deletes SQL fixture results and their samples. */
    private void deleteFixtureResults(List<UUID> results) {
        List<UUID> samples = jdbc.sql("SELECT sample_id FROM result WHERE id IN (:ids)")
                .param("ids", results)
                .query(UUID.class)
                .list();
        jdbc.sql("DELETE FROM result WHERE id IN (:ids)").param("ids", results).update();
        jdbc.sql("DELETE FROM sample WHERE id IN (:ids)").param("ids", samples).update();
    }

    // ---- keyset paging helpers ----

    /** Next free day of 2020 for SQL fixture rows (no other test receives samples in 2020). */
    private static final AtomicInteger FIXTURE_DAYS = new AtomicInteger();

    /**
     * Sequence of the fixture rows' accession numbers, {@code NPHRL-200101-0001} onwards: a prefix no other test
     * uses (the API numbers samples by their day, and these tests never register a sample on 1 January 2020).
     */
    private static final AtomicInteger FIXTURE_ACCESSIONS = new AtomicInteger();

    private static Instant fixtureDay() {
        return Instant.parse("2020-01-01T00:00:00Z").plus(FIXTURE_DAYS.getAndIncrement(), ChronoUnit.DAYS);
    }

    private record FixtureTest(UUID test, UUID formSchema) {}

    /** A test of its own with one form version, so these rows never mix with the configured tests. */
    private FixtureTest fixtureTest(UUID department) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        String code = "keyset" + Long.toHexString(System.nanoTime());
        UUID test = fixtures.numericTest(department, code, "mmol/L");
        return new FixtureTest(test, fixtures.formSchema(department, test, 1));
    }

    private UUID fixturePatient() {
        return new SqlFixtures(jdbc).patient(randomPatientCode());
    }

    /** One sample and its result, received at {@code receivedAt}, with the next fixture accession number. */
    private UUID fixtureResult(UUID department, FixtureTest test, UUID patient, Instant receivedAt) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        int sequence = FIXTURE_ACCESSIONS.incrementAndGet();
        assertThat(sequence).as("fixture accession numbers left").isLessThanOrEqualTo(9_999);
        UUID sample = fixtures.sample(department, patient, "NPHRL-200101-%04d".formatted(sequence), receivedAt);
        return fixtures.qualitativeResult(
                department, sample, test.test(), test.formSchema(), receivedAt, userId(ADMIN));
    }

    /**
     * Five Haem/Chem samples one hour apart (glucose and WBC on each, the middle glucose VERIFIED), one more just
     * outside the range, and five Serology rows at the same times: the window of this test's day after the three
     * samples of {@link #threeSamplesInAPrivateWindow()}.
     *
     * @param glucose the glucose result ids, oldest first
     * @param serology the Serology result ids, oldest first
     */
    private record FilterWindow(Instant from, Instant to, List<String> glucose, List<UUID> serology) {}

    private FilterWindow filterWindow() throws Exception {
        Instant from = start.plus(4, ChronoUnit.HOURS);
        Instant to = from.plus(5, ChronoUnit.HOURS);
        List<String> glucose = new ArrayList<>();
        for (int i = 0; i <= 5; i++) {
            Map<String, Object> sample = sampleBody("haem-chem");
            sample.put("receivedAt", from.plus(i, ChronoUnit.HOURS).toString());
            sample.remove("collectedAt");
            String accession =
                    registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();
            String id = enterResult(
                            HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0)))
                    .get("id")
                    .asString();
            if (i < 5) {
                glucose.add(id);
                enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "wbc", 1, Map.of("value", 6.8)));
            }
        }
        jdbc.sql("UPDATE result SET status = 'VERIFIED' WHERE id = :id")
                .param("id", UUID.fromString(glucose.get(2)))
                .update();
        FixtureTest serologyTest = fixtureTest(SEROLOGY);
        UUID patient = fixturePatient();
        List<UUID> serology = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            serology.add(fixtureResult(SEROLOGY, serologyTest, patient, from.plus(i, ChronoUnit.HOURS)));
        }
        return new FilterWindow(from, to, glucose, serology);
    }

    /** Ids of a department's results in {@code [from, to)} in the list's order, as PostgreSQL orders uuids. */
    private List<String> expectedIds(UUID department, Instant from, Instant to, boolean ascending) {
        String direction = ascending ? "ASC" : "DESC";
        return jdbc.sql("SELECT id::text FROM result WHERE department_id = :department AND received_at >= :from"
                        + " AND received_at < :to ORDER BY received_at " + direction + ", id " + direction)
                .param("department", department)
                .param("from", utc(from))
                .param("to", utc(to))
                .query(String.class)
                .list();
    }

    /** Haem/Chem rows of the window after {@code position} newest first, optionally of one test or status. */
    private List<String> expectedAfter(FilterWindow window, String test, String status, KeysetCursor position) {
        return jdbc.sql("""
                        SELECT r.id::text FROM result r JOIN test_definition t ON t.id = r.test_definition_id
                         WHERE r.department_id = :department AND r.received_at >= :from AND r.received_at < :to
                           AND (CAST(:test AS text) IS NULL OR t.code = :test)
                           AND (CAST(:status AS text) IS NULL OR r.status = :status)
                           AND (r.received_at, r.id) < (:at, :id)
                         ORDER BY r.received_at DESC, r.id DESC
                        """)
                .param("department", HAEM_CHEM)
                .param("from", utc(window.from()))
                .param("to", utc(window.to()))
                .param("test", test)
                .param("status", status)
                .param("at", utc(position.at()))
                .param("id", position.id())
                .query(String.class)
                .list();
    }

    /** A department's rows of the window on the far side of {@code position} (newest first), as the list returns them. */
    private List<String> expectedAfterOrBefore(FilterWindow window, UUID department, KeysetCursor position) {
        boolean after = position.direction() == KeysetCursor.Direction.AFTER;
        return jdbc.sql("SELECT id::text FROM result WHERE department_id = :department AND received_at >= :from"
                        + " AND received_at < :to AND (received_at, id) " + (after ? "<" : ">") + " (:at, :id)"
                        + " ORDER BY received_at DESC, id DESC")
                .param("department", department)
                .param("from", utc(window.from()))
                .param("to", utc(window.to()))
                .param("at", utc(position.at()))
                .param("id", position.id())
                .query(String.class)
                .list();
    }

    private Instant receivedAt(UUID result) {
        return jdbc.sql("SELECT received_at FROM result WHERE id = :id")
                .param("id", result)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** Pages from the first, following nextCursor until it is null. */
    private List<JsonNode> walkForward(String query) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = list(query);
        pages.add(page);
        while (!cursorOf(page, "nextCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = list(query + "&cursor=" + page.get("nextCursor").asString());
            pages.add(page);
        }
        return pages;
    }

    /** {@code last} and the pages before it, following previousCursor until it is null; first page first. */
    private List<JsonNode> walkBackward(String query, JsonNode last) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = last;
        pages.addFirst(page);
        while (!cursorOf(page, "previousCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = list(query + "&cursor=" + page.get("previousCursor").asString());
            pages.addFirst(page);
        }
        return pages;
    }

    /** The cursor field, which every page has (a string, or null at that end). */
    private static JsonNode cursorOf(JsonNode page, String field) {
        assertThat(page.has(field)).as(field).isTrue();
        return page.get(field);
    }

    /** No previous page on the first, no next page on the last, both on every other page. */
    private static void assertEnds(List<JsonNode> pages) {
        for (int i = 0; i < pages.size(); i++) {
            assertThat(cursorOf(pages.get(i), "previousCursor").isNull())
                    .as("previous of page %d", i)
                    .isEqualTo(i == 0);
            assertThat(cursorOf(pages.get(i), "nextCursor").isNull())
                    .as("next of page %d", i)
                    .isEqualTo(i == pages.size() - 1);
            assertNoOffsetFields(pages.get(i));
        }
    }

    private static List<String> allIds(List<JsonNode> pages) {
        List<String> ids = new ArrayList<>();
        pages.forEach(page -> ids.addAll(ids(page)));
        return ids;
    }

    private static List<JsonNode> concat(List<JsonNode> a, List<JsonNode> b) {
        List<JsonNode> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    private static List<String> strings(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }

    private JsonNode list(String query) throws Exception {
        MvcResult result = getAs(HAEM_CHEM_ENTRY, RESULTS + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }

    private static List<Instant> receivedTimes(JsonNode page) {
        List<Instant> times = new ArrayList<>();
        page.get("items")
                .forEach(item -> times.add(Instant.parse(item.get("receivedAt").asString())));
        return times;
    }

    /** UTC instants ({@code ...Z}) need no escaping in a query (MockMvc encodes the URI template itself). */
    private static String encode(Instant instant) {
        return instant.toString();
    }
}
