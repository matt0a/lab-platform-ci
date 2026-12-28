package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * The result of {@link QcEvaluator#evaluateStream}: every reading's evaluation in {@code (measured_at, id)} order,
 * and the derived status of every run that has at least one reading, in the order of each run's first reading. Two
 * evaluations are equal when their reading and run lists are equal.
 */
public final class QcStreamEvaluation {

    private final List<ReadingEvaluation> readings;
    private final List<RunEvaluation> runs;
    private final Map<UUID, ReadingEvaluation> readingsById = new HashMap<>();
    private final Map<UUID, RunEvaluation> runsById = new HashMap<>();

    QcStreamEvaluation(List<ReadingEvaluation> readings, List<RunEvaluation> runs) {
        this.readings = List.copyOf(readings);
        this.runs = List.copyOf(runs);
        this.readings.forEach(reading -> readingsById.put(reading.readingId(), reading));
        this.runs.forEach(run -> runsById.put(run.runId(), run));
    }

    /** Every reading's evaluation, in {@code (measured_at, id)} order. */
    public List<ReadingEvaluation> readings() {
        return readings;
    }

    /** Every run's derived status, in the order of each run's first reading. */
    public List<RunEvaluation> runs() {
        return runs;
    }

    /**
     * The evaluation of one reading of the stream.
     *
     * @throws NoSuchElementException if the reading was not in the stream
     */
    public ReadingEvaluation reading(UUID readingId) {
        ReadingEvaluation reading = readingsById.get(readingId);
        if (reading == null) {
            throw new NoSuchElementException("Reading " + readingId + " was not in the evaluated stream.");
        }
        return reading;
    }

    /**
     * The derived status of one run of the stream.
     *
     * @throws NoSuchElementException if no reading of the run was in the stream
     */
    public RunEvaluation run(UUID runId) {
        RunEvaluation run = runsById.get(runId);
        if (run == null) {
            throw new NoSuchElementException("Run " + runId + " has no reading in the evaluated stream.");
        }
        return run;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof QcStreamEvaluation that && readings.equals(that.readings) && runs.equals(that.runs);
    }

    @Override
    public int hashCode() {
        return 31 * readings.hashCode() + runs.hashCode();
    }

    @Override
    public String toString() {
        return "QcStreamEvaluation[readings=" + readings + ", runs=" + runs + "]";
    }
}
