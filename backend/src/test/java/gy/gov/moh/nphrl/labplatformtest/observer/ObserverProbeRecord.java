package gy.gov.moh.nphrl.labplatformtest.observer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * A test-only entity for {@code StatementObserverTest}'s JPA case (main-application plan M4.2c). It lives OUTSIDE the
 * application's package on purpose ({@code labplatformtest}), so no test context of the application, whose entity scan
 * covers the application's package on the test class path, ever maps it (as {@code DumpProbeRecord}).
 */
@Entity
@Table(name = "statement_observer_probe")
public class ObserverProbeRecord {

    @Id
    private UUID id;

    @Column(name = "note", nullable = false)
    private String note;

    protected ObserverProbeRecord() {}

    public ObserverProbeRecord(UUID id, String note) {
        this.id = id;
        this.note = note;
    }

    public UUID getId() {
        return id;
    }

    public String getNote() {
        return note;
    }
}
