package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * An antibiotic of a card expected to be "not claimed" for an organism on that card, in one cards release (table
 * {@code ast_card_exclusion}, migration R7; stage 6, M6.7). A fact about what the card reports.
 * Versioned by release, as {@link AstCardGroup}.
 */
@Entity
@Table(name = "ast_card_exclusion")
@Immutable
public class AstCardExclusion {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "release_id", nullable = false, updatable = false)
    private UUID releaseId;

    @Column(name = "card_code", nullable = false, updatable = false)
    private String cardCode;

    @Column(name = "antibiotic_code", nullable = false, updatable = false)
    private String antibioticCode;

    @Column(name = "organism_code", nullable = false, updatable = false)
    private String organismCode;

    protected AstCardExclusion() {
        // for JPA
    }

    AstCardExclusion(UUID releaseId, String cardCode, String antibioticCode, String organismCode) {
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
        this.cardCode = Objects.requireNonNull(cardCode, "cardCode");
        this.antibioticCode = Objects.requireNonNull(antibioticCode, "antibioticCode");
        this.organismCode = Objects.requireNonNull(organismCode, "organismCode");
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

    public String getAntibioticCode() {
        return antibioticCode;
    }

    public String getOrganismCode() {
        return organismCode;
    }

    /** The row as one text, for comparing a release's set with its file. */
    String line() {
        return cardCode + "|" + antibioticCode + "|" + organismCode;
    }
}
