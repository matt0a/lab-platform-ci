package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.exports.internal.PdfFonts.Face;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The PDF summary's text gate (plan S3.10, U1-10 and U1-12): what {@link PdfText#require} refuses (controls, separators,
 * format characters such as U+2060 and the bidi controls, characters without a glyph), that it never changes or
 * interprets the text, and that every pinned text and every configured name the summary can print has glyphs in each
 * face.
 */
class PdfTextTest {

    private static final PdfFonts FONTS = new PdfFonts();

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Path CONFIG = Path.of("src/main/resources/config");

    @Test
    void markupIsTextAndPassesUnchanged() {
        PdfFonts.Metrics regular = FONTS.metrics(Face.REGULAR);
        for (String text : List.of(
                "<b>&amp;</b>",
                "%PDF-1.7 /JavaScript (app.alert)",
                "24 Aug" + NumberText.RANGE_DASH + "21 Nov 2026",
                NumberText.NO_VALUE,
                "100.0% to 100.0%",
                "")) {
            assertThat(PdfText.require(text, regular)).isSameAs(text);
        }
    }

    @Test
    void controlFormatAndSeparatorCharactersAreRefused() {
        List<Integer> refused = new ArrayList<>();
        for (int c = 0x00; c <= 0x1F; c++) {
            refused.add(c);
        }
        for (int c = 0x7F; c <= 0x9F; c++) {
            refused.add(c);
        }
        refused.addAll(List.of(0x2060, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069));
        refused.addAll(List.of(0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF, 0x00AD, 0x2028, 0x2029, 0xE000));
        for (Face face : Face.values()) {
            for (int codePoint : refused) {
                String text = "Tests" + Character.toString(codePoint) + "completed";
                assertThatThrownBy(() -> PdfText.require(text, FONTS.metrics(face)))
                        .as("%s U+%04X", face, codePoint)
                        .isInstanceOf(PdfText.UnsafeText.class)
                        .hasMessage(PdfText.REFUSED)
                        .hasMessageNotContaining("Tests");
            }
        }
    }

    @Test
    void aCharacterWithoutAGlyphIsRefused() {
        PdfFonts.Metrics regular = FONTS.metrics(Face.REGULAR);
        // A CJK ideograph, an emoji outside the Basic Multilingual Plane, an unpaired surrogate.
        for (String text : List.of(
                Character.toString(0x4E00),
                Character.toString(0x1F600),
                String.valueOf((char) 0xD800),
                "a" + (char) 0xDC00)) {
            assertThatThrownBy(() -> PdfText.require(text, regular)).isInstanceOf(PdfText.UnsafeText.class);
        }
    }

    /** Every pinned text the summary can print, in every face it may be drawn in. */
    @ParameterizedTest
    @EnumSource(Face.class)
    void everyPinnedTextHasGlyphs(Face face) throws IllegalAccessException {
        List<String> texts = new ArrayList<>();
        for (Class<?> holder :
                List.of(SummaryPdf.class, SummaryTexts.class, NumberText.class, CultureExportSummary.class)) {
            texts.addAll(stringConstants(holder));
        }
        texts.addAll(CultureExportSummary.PHENOTYPE_LABELS.values());
        texts.addAll(List.of(
                SummaryTexts.lowConfidenceNote("29", "eligible results"),
                SummaryTexts.noDataLine(
                        TrendTable.Kind.POSITIVITY,
                        java.time.LocalDate.of(2026, 8, 24),
                        java.time.LocalDate.of(2026, 11, 21)),
                SummaryTexts.positivityLine("Dengue IgM positivity", 0.126, 0.074, 0.208, 95),
                SummaryTexts.turnaroundLine(266, 312.0, "90th percentile (P90)", 540.0)));
        assertThat(texts).hasSizeGreaterThan(40);
        for (String text : texts) {
            PdfText.require(text, FONTS.metrics(face));
        }
    }

    /**
     * Every configured name the summary can print: department, test and facility names, KPI labels and chart titles, in
     * every face.
     */
    @ParameterizedTest
    @EnumSource(Face.class)
    void everyConfiguredNameHasGlyphs(Face face) throws IOException {
        List<String> names = configuredNames();
        assertThat(names).hasSizeGreaterThan(20);
        for (String name : names) {
            assertThat(PdfText.require(name, FONTS.metrics(face))).isEqualTo(name);
        }
    }

    private static List<String> configuredNames() throws IOException {
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.list(CONFIG.resolve("departments"))) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".json")).toList()) {
                JsonNode department = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
                names.add(department.get("name").asString());
                department
                        .get("tests")
                        .forEach(test -> names.add(test.get("name").asString()));
                JsonNode dashboard = department.get("dashboard");
                if (dashboard != null) {
                    if (dashboard.has("kpis")) {
                        dashboard
                                .get("kpis")
                                .forEach(kpi -> names.add(kpi.get("label").asString()));
                    }
                    if (dashboard.has("charts")) {
                        dashboard
                                .get("charts")
                                .forEach(chart -> names.add(chart.get("title").asString()));
                    }
                }
            }
        }
        JsonNode facilities =
                JSON.readTree(Files.readString(CONFIG.resolve("facilities.json"), StandardCharsets.UTF_8));
        facilities.get("facilities").forEach(facility -> {
            names.add(facility.get("code").asString());
            names.add(facility.get("name").asString());
        });
        return names;
    }

    static List<String> stringConstants(Class<?> holder) throws IllegalAccessException {
        List<String> texts = new ArrayList<>();
        for (Field field : holder.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers) && field.getType() == String.class) {
                field.setAccessible(true);
                texts.add((String) field.get(null));
            }
        }
        return texts;
    }
}
