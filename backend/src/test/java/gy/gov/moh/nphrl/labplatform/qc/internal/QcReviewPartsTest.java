package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * The pure parts of plan S2.6b, without Spring: the Levey-Jennings lines (exact decimals from the lot's targets), the
 * query parameters, and the corrective-action text rules.
 */
class QcReviewPartsTest {

    @Test
    void theLinesAreTheTargetMeanPlusAndMinusExactMultiplesOfTheTargetSd() {
        // The glucose level 1 lot of the department config: mean 5.0, SD 0.15 (illustrative, D12).
        QcLeveyJenningsResponse.Limits limits =
                QcLeveyJenningsResponse.Limits.of(new BigDecimal("5.0"), new BigDecimal("0.15"));

        assertThat(limits.mean()).isEqualByComparingTo("5.0");
        assertThat(limits.sd()).isEqualByComparingTo("0.15");
        assertThat(limits.plus1Sd()).isEqualByComparingTo("5.15");
        assertThat(limits.minus1Sd()).isEqualByComparingTo("4.85");
        assertThat(limits.plus2Sd()).isEqualByComparingTo("5.30");
        assertThat(limits.minus2Sd()).isEqualByComparingTo("4.70");
        assertThat(limits.plus3Sd()).isEqualByComparingTo("5.45");
        assertThat(limits.minus3Sd()).isEqualByComparingTo("4.55");
        assertThat(limits.plus3Sd().toPlainString())
                .as("exact, never a binary floating-point approximation")
                .isEqualTo("5.45");
    }

    @Test
    void theQueryNeedsALotIdAndAnOrderedRangeWithOffsets() {
        UUID lot = UUID.randomUUID();

        QcLeveyJenningsQuery all = QcLeveyJenningsQuery.parse(lot.toString(), null, " ");
        assertThat(all.lot()).isEqualTo(lot);
        assertThat(all.from()).isNull();
        assertThat(all.to()).isNull();
        assertThat(all.fromOrEarliest()).isEqualTo(QcLeveyJenningsQuery.EARLIEST);
        assertThat(all.toOrLatest()).isEqualTo(QcLeveyJenningsQuery.LATEST);

        QcLeveyJenningsQuery range =
                QcLeveyJenningsQuery.parse(lot.toString(), "2026-11-01T00:00:00-04:00", "2026-11-02T00:00:00-04:00");
        assertThat(range.from()).isEqualTo(Instant.parse("2026-11-01T04:00:00Z"));
        assertThat(range.to()).isEqualTo(Instant.parse("2026-11-02T04:00:00Z"));

        assertRefused(() -> QcLeveyJenningsQuery.parse(null, null, null));
        assertRefused(() -> QcLeveyJenningsQuery.parse("lot-1", null, null));
        assertRefused(() -> QcLeveyJenningsQuery.parse(lot.toString(), "2026-11-01", null));
        assertRefused(() -> QcLeveyJenningsQuery.parse(lot.toString(), "2026-11-02T00:00:00Z", "2026-11-01T00:00:00Z"));
        assertRefused(() -> QcLeveyJenningsQuery.parse(lot.toString(), "2026-11-01T00:00:00Z", "2026-11-01T00:00:00Z"));
        assertRefused(() -> QcLeveyJenningsQuery.parse(lot.toString(), "1899-12-31T23:59:59Z", null));
        assertRefused(() -> QcLeveyJenningsQuery.parse(lot.toString(), null, "9999-01-01T00:00:00Z"));
    }

    @Test
    void anActionIsNotBlankAtMost1000CharactersAndHasNoControlCharactersOtherThanTabsAndLineBreaks() {
        assertThat(QcEvaluationService.actionTextProblem("Re-ran the controls."))
                .isNull();
        assertThat(QcEvaluationService.actionTextProblem("Line one\r\n\tline two"))
                .isNull();
        assertThat(QcEvaluationService.actionTextProblem("x".repeat(1000))).isNull();

        assertThat(QcEvaluationService.actionTextProblem(null)).isEqualTo("is required");
        assertThat(QcEvaluationService.actionTextProblem(" \n ")).isEqualTo("is required");
        assertThat(QcEvaluationService.actionTextProblem("x".repeat(1001)))
                .isEqualTo("must be at most 1000 characters");
        assertThat(QcEvaluationService.actionTextProblem("a\u0000b")).isEqualTo("must not contain control characters");
        assertThat(QcEvaluationService.actionTextProblem("a\u001bb")).isEqualTo("must not contain control characters");
        assertThat(QcEvaluationService.actionTextProblem("a\u0085b")).isEqualTo("must not contain control characters");
    }

    /**
     * Privacy review of S2.6b: invisible characters that change how a text displays are refused with the same fixed
     * message: Unicode format characters (bidi controls, zero-width characters, the BOM) and the line and paragraph
     * separators.
     */
    @Test
    void invisibleFormatCharactersAndUnicodeSeparatorsAreRefused() {
        for (String refused : List.of(
                "a‮b", // right-to-left override
                "a‪b", // left-to-right embedding
                "a⁦b", // left-to-right isolate
                "a​b", // zero-width space
                "a‍b", // zero-width joiner
                "a\u2060b", // word joiner
                "a﻿b", // byte order mark
                "a­b", // soft hyphen
                "a b", // line separator
                "a b")) { // paragraph separator
            assertThat(QcEvaluationService.actionTextProblem(refused))
                    .as("U+%04X", (int) refused.charAt(1))
                    .isEqualTo("must not contain control characters");
        }
        assertThat(QcEvaluationService.actionTextProblem("Re-ran the controls; within ±2 SD, 5 µmol/L, café"))
                .as("ordinary non-ASCII text is fine")
                .isNull();
    }

    /**
     * S2.6b review, round 2 (Codex and the security review): the text is judged by Unicode code point, not by UTF-16
     * unit. Supplementary format characters (tag characters such as U+E0001 and U+E0061, written as a surrogate pair),
     * unpaired surrogates, private-use and unassigned code points are refused with the same fixed message; ordinary
     * supplementary characters are fine.
     */
    @Test
    void theTextIsJudgedByCodePoint() {
        for (String refused : List.of(
                "a" + new String(Character.toChars(0xE0001)) + "b", // language tag (FORMAT, supplementary)
                "a" + new String(Character.toChars(0xE0061)) + "b", // tag latin small letter a
                "a\uD800b", // unpaired high surrogate
                "a\uDC00b", // unpaired low surrogate
                "ab\uD800", // high surrogate at the end
                "ab", // private use (BMP)
                "a" + new String(Character.toChars(0xF0000)) + "b", // supplementary private use
                "a͸b")) { // unassigned
            assertThat(QcEvaluationService.actionTextProblem(refused))
                    .as(refused.codePoints()
                            .mapToObj(cp -> String.format("U+%04X", cp))
                            .toList()
                            .toString())
                    .isEqualTo("must not contain control characters");
        }
        assertThat(QcEvaluationService.actionTextProblem("Checked with the 𝜎 reference (synthetic)"))
                .as("an ordinary supplementary letter (U+1D70E) is fine")
                .isNull();
        assertThat(QcEvaluationService.actionTextProblem("x".repeat(999) + new String(Character.toChars(0x1D70E))))
                .as("the limit counts UTF-16 units, never allowing more than the database's 1000 code points")
                .isEqualTo("must be at most 1000 characters");
    }

    private static void assertRefused(Runnable parse) {
        assertThatThrownBy(parse::run)
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        refused -> assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
