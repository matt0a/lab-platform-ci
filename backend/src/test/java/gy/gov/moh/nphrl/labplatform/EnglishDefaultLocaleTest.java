package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link LabPlatformApplication#useEnglishUnlessAlready()} (plan M2.6c, Amendment 13, correction 4; the early privacy
 * read): a non-English default becomes English, so that Tomcat's log lines are worded as the table of known lines
 * expects; an English default stays exactly as it is, whatever its country, so no running machine changes its number
 * or date formatting. The JVM's defaults (the locale and both categories) are saved and restored around each case.
 */
class EnglishDefaultLocaleTest {

    private Locale saved;
    private Locale savedDisplay;
    private Locale savedFormat;

    @BeforeEach
    void save() {
        saved = Locale.getDefault();
        savedDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        savedFormat = Locale.getDefault(Locale.Category.FORMAT);
    }

    @AfterEach
    void restore() {
        Locale.setDefault(saved);
        Locale.setDefault(Locale.Category.DISPLAY, savedDisplay);
        Locale.setDefault(Locale.Category.FORMAT, savedFormat);
    }

    @Test
    void aFrenchDefaultBecomesEnglish() {
        Locale.setDefault(Locale.FRANCE);

        LabPlatformApplication.useEnglishUnlessAlready();

        assertThat(Locale.getDefault()).isEqualTo(Locale.ENGLISH);
        assertThat(Locale.getDefault(Locale.Category.FORMAT)).isEqualTo(Locale.ENGLISH);
        assertThat(Locale.getDefault(Locale.Category.DISPLAY)).isEqualTo(Locale.ENGLISH);
    }

    @Test
    void anotherLanguageBecomesEnglishToo() {
        Locale.setDefault(Locale.forLanguageTag("de-DE"));

        LabPlatformApplication.useEnglishUnlessAlready();

        assertThat(Locale.getDefault()).isEqualTo(Locale.ENGLISH);
    }

    @Test
    void anEnglishDefaultIsLeftAsItIsWhateverItsCountry() {
        for (Locale english : new Locale[] {Locale.forLanguageTag("en-GY"), Locale.US, Locale.ENGLISH}) {
            Locale.setDefault(english);

            LabPlatformApplication.useEnglishUnlessAlready();

            assertThat(Locale.getDefault()).as(english.toLanguageTag()).isSameAs(english);
        }
    }
}
