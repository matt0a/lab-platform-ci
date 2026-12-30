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
 * An organism group a card serves, in one cards release (table {@code ast_card_group}, migration R7; stage 6, M6.7).
 * Versioned by release: inserted once by the loader, never updated or deleted ({@link Immutable};
 * the repository offers an insert and finders only). Reference data, not department-owned.
 */
@Entity
@Table(name = "ast_card_group")
@Immutable
public class AstCardGroup {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "release_id", nullable = false, updatable = false)
    private UUID releaseId;

    @Column(name = "card_code", nullable = false, updatable = false)
    private String cardCode;

    @Column(name = "group_code", nullable = false, updatable = false)
    private String groupCode;

    protected AstCardGroup() {
        // for JPA
    }

    AstCardGroup(UUID releaseId, String cardCode, String groupCode) {
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
        this.cardCode = Objects.requireNonNull(cardCode, "cardCode");
        this.groupCode = Objects.requireNonNull(groupCode, "groupCode");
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

    public String getGroupCode() {
        return groupCode;
    }

    /** The row as one text, for comparing a release's set with its file. */
    String line() {
        return cardCode + "|" + groupCode;
    }
}
