package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.AstCards;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * One entry of a card, in one cards release (table {@code ast_card_entry}, migration R7; stage 6, M6.7):
 * an antibiotic or a screening test at its place in the card's printed order. Versioned by release, as
 * {@link AstCardGroup}.
 */
@Entity
@Table(name = "ast_card_entry")
@Immutable
public class AstCardEntry {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "release_id", nullable = false, updatable = false)
    private UUID releaseId;

    @Column(name = "card_code", nullable = false, updatable = false)
    private String cardCode;

    @Column(nullable = false, updatable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_kind", nullable = false, updatable = false)
    private AstCards.EntryKind entryKind;

    @Column(name = "antibiotic_code", updatable = false)
    private String antibioticCode;

    @Column(name = "screen_test_code", updatable = false)
    private String screenTestCode;

    @Column(name = "urine_only", nullable = false, updatable = false)
    private boolean urineOnly;

    protected AstCardEntry() {
        // for JPA
    }

    AstCardEntry(UUID releaseId, String cardCode, CardReleaseFile.EntryLine line) {
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
        this.cardCode = Objects.requireNonNull(cardCode, "cardCode");
        this.position = line.position();
        this.entryKind = line.kind();
        this.antibioticCode = line.antibioticCode();
        this.screenTestCode = line.screenTestCode();
        this.urineOnly = line.urineOnly();
    }

    public UUID getId() {
        return id;
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public String getCardCode() {
        return cardCode;
    }

    public int getPosition() {
        return position;
    }

    public AstCards.EntryKind getEntryKind() {
        return entryKind;
    }

    public String getAntibioticCode() {
        return antibioticCode;
    }

    public String getScreenTestCode() {
        return screenTestCode;
    }

    public boolean isUrineOnly() {
        return urineOnly;
    }

    /** The row as one text, for comparing a release's set with its file. */
    String line() {
        return line(cardCode, position, entryKind, antibioticCode, screenTestCode, urineOnly);
    }

    /** The text {@link #line()} gives for these values. */
    static String line(
            String card, int position, AstCards.EntryKind kind, String antibiotic, String screen, boolean urineOnly) {
        return card + "|" + position + "|" + kind + "|" + antibiotic + "|" + screen + "|" + urineOnly;
    }
}
