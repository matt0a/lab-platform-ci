package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Seeds QC lots, runs and raw readings (plan S1.10) from the QC configuration ({@link QcConfigDirectory}) with
 * {@link QcSeedGenerator}. Seeded already as soon as any QC lot, run or reading exists. Before writing or deleting,
 * it takes the per-test QC lock of every configured test (the lock all QC writes and evaluations take, S2.3a).
 */
@Component
@SeedEnabled
@Order(QcSeed.ORDER)
class QcSeed implements SeedComponent {

    /** After the S1.9 patients, samples and results ({@link ClinicalSeed#ORDER}). */
    static final int ORDER = 200;

    private final QcConfigDirectory qcConfig;
    private final SeedJdbc jdbc;
    private final QcSeedGenerator generator = new QcSeedGenerator();

    QcSeed(QcConfigDirectory qcConfig, SeedJdbc jdbc) {
        this.qcConfig = qcConfig;
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "qc";
    }

    @Override
    public Map<String, Long> counts() {
        return counts(jdbc.count(SeedTable.QC_LOT), jdbc.count(SeedTable.QC_RUN), jdbc.count(SeedTable.QC_MEASUREMENT));
    }

    @Override
    public Map<String, Long> seed(SeedContext context) {
        List<QcTest> tests = qcConfig.findAll();
        lockEveryTest(tests);
        QcSeedData data = generator.generate(tests, context);
        jdbc.insertQcLots(data.lots());
        jdbc.insertQcRuns(data.runs());
        jdbc.insertQcMeasurements(data.measurements(), SeedUsers.dataEntryUsers(jdbc));
        return counts(
                data.lots().size(), data.runs().size(), data.measurements().size());
    }

    @Override
    public Map<String, Long> deleteSynthetic() {
        lockEveryTest(qcConfig.findAll());
        // Plan S2.3b (seed ordering): the Stage 2 and 3 rows that depend on synthetic runs go first (S2.6b, S3.3).
        // Alerts go here, before the clinical seed's reset too (components reset in reverse order): from S3b.11 an
        // alert may point at a synthetic result.
        long notifications = jdbc.deleteSynthetic(SeedTable.NOTIFICATION);
        long alerts = jdbc.deleteSynthetic(SeedTable.ALERT_EVENT);
        long correctiveActions = jdbc.deleteSynthetic(SeedTable.QC_CORRECTIVE_ACTION);
        long measurements = jdbc.deleteSynthetic(SeedTable.QC_MEASUREMENT);
        long runs = jdbc.deleteSynthetic(SeedTable.QC_RUN);
        long lots = jdbc.deleteSynthetic(SeedTable.QC_LOT);
        Map<String, Long> deleted = counts(lots, runs, measurements);
        deleted.put("corrective actions", correctiveActions);
        deleted.put("alerts", alerts);
        deleted.put("notifications", notifications);
        return deleted;
    }

    /** The per-test QC locks of S2.3a, in configuration order, held until the seed transaction ends. */
    private void lockEveryTest(List<QcTest> tests) {
        tests.forEach(test -> jdbc.lockQcTest(test.departmentId(), test.testDefinitionId()));
    }

    private static Map<String, Long> counts(long lots, long runs, long measurements) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("lots", lots);
        counts.put("runs", runs);
        counts.put("measurements", measurements);
        return counts;
    }
}
