package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcRunSubjects;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link QcRunSubjects} through the QC repositories (department filter; plan S3.3). Runs whose department lacks
 * {@code QC_READ} in the current scope are left out.
 *
 * <p><b>QC readiness</b> (S2.5 contract). The run's department, test and time never depend on an evaluation, so they are
 * always returned. Which lot carries a rule does: it is read from the stored findings only when every stored reading
 * has been evaluated ({@link QcReadiness#isReady()}) and only from evaluated readings; otherwise the link falls back to
 * the run's first lot. An alert's link never makes a notification unavailable.
 */
@Service
class QcRunSubjectsAdapter implements QcRunSubjects {

    private static final Comparator<QcLot> LOT_ORDER = Comparator.comparing(
                    QcLot::getLevel, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(QcLot::getControlName, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(QcLot::getId);

    private static final Comparator<QcMeasurement> EVALUATOR_ORDER =
            Comparator.comparing(QcMeasurement::getMeasuredAt).thenComparing(QcMeasurement::getId);

    private final QcRunRepository runs;
    private final QcMeasurementRepository measurements;
    private final QcLotRepository lots;
    private final QcReadiness readiness;

    QcRunSubjectsAdapter(
            QcRunRepository runs, QcMeasurementRepository measurements, QcLotRepository lots, QcReadiness readiness) {
        this.runs = runs;
        this.measurements = measurements;
        this.lots = lots;
        this.readiness = readiness;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, QcRunSubject> describe(Collection<UUID> runIds) {
        AccessContext access = AccessContextHolder.require();
        if (runIds.isEmpty()) {
            return Map.of();
        }
        List<QcRun> visible = runs.findAllById(Set.copyOf(runIds)).stream()
                .filter(run -> access.hasPermission(run.getDepartmentId(), Permission.QC_READ))
                .toList();
        if (visible.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<QcMeasurement>> readingsByRun = new HashMap<>();
        Set<UUID> lotIds = new HashSet<>();
        for (QcMeasurement reading :
                measurements.findByQcRunIdIn(visible.stream().map(QcRun::getId).toList())) {
            readingsByRun
                    .computeIfAbsent(reading.getQcRunId(), id -> new java.util.ArrayList<>())
                    .add(reading);
            lotIds.add(reading.getQcLotId());
        }
        Map<UUID, QcLot> lotsById = new HashMap<>();
        lots.findAllById(lotIds).forEach(lot -> lotsById.put(lot.getId(), lot));
        boolean findingsTrusted = readiness.isReady();

        Map<UUID, QcRunSubject> subjects = new LinkedHashMap<>();
        for (QcRun run : visible) {
            List<QcMeasurement> readings = readingsByRun.getOrDefault(run.getId(), List.of());
            UUID firstLot = readings.stream()
                    .map(reading -> lotsById.get(reading.getQcLotId()))
                    .filter(java.util.Objects::nonNull)
                    .min(LOT_ORDER)
                    .map(QcLot::getId)
                    .orElse(null);
            Map<String, UUID> lotsByRule = new HashMap<>();
            if (findingsTrusted) {
                readings.stream()
                        .filter(QcMeasurement::isEvaluated)
                        .sorted(EVALUATOR_ORDER)
                        .forEach(reading -> reading.getViolations()
                                .forEach(violation -> lotsByRule.putIfAbsent(violation.code(), reading.getQcLotId())));
            }
            subjects.put(
                    run.getId(),
                    new QcRunSubject(
                            run.getId(),
                            run.getDepartmentId(),
                            run.getTestDefinitionId(),
                            run.getRunAt(),
                            lotsByRule,
                            firstLot));
        }
        return subjects;
    }
}
