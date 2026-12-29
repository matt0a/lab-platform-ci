package gy.gov.moh.nphrl.labplatformtest.dump;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * A test-only entity for {@code HibernateEntityDumpIT} (plan M2.6f): one field that holds a synthetic marker. It lives
 * OUTSIDE the application's package on purpose ({@code labplatformtest}, not {@code labplatform}), so that no test
 * context of the application, whose entity scan covers the application's package on the test class path, ever maps it.
 */
@Entity
@Table(name = "dump_probe_record")
public class DumpProbeRecord {

    @Id
    private UUID id;

    @Column(name = "note", nullable = false)
    private String note;

    protected DumpProbeRecord() {}

    public DumpProbeRecord(UUID id, String note) {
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
