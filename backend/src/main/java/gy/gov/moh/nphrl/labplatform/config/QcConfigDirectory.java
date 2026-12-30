package gy.gov.moh.nphrl.labplatform.config;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only QC configuration of the departments, from the {@code qc} section of each department file
 * (department-config skill), loaded at startup: the control levels of numeric tests with the lot in use and its
 * target mean and SD, the kit controls of qualitative tests with the reading each must give, and the limit controls of
 * qualitative tests with a fixed, one-sided kit limit each (D107, the HIV Ag/Ab ELISA).
 *
 * <p>Part of the config module's public API, first used by the synthetic seed (step S1.10) to create QC lots; the
 * QC module will read lot targets the same way. Configuration, not data: it holds no patient information. Calls need
 * an access scope and return only the departments it can see (the department filter applies to the test lookup).
 */
public interface QcConfigDirectory {

    /**
     * How many target SDs on each side of a control lot's target mean must lie inside its test's plausible range (plan
     * S2.16, D69). QC entry refuses a reading outside the plausible range, and a run is rejected from 3 SD (1-3s), so
     * with this margin the range never swallows a real QC failure: the loader refuses a configured lot that does not
     * fit, and the synthetic seed a lot it would create.
     */
    int PLAUSIBLE_RANGE_MARGIN_SD = 10;

    /**
     * True if {@code mean} ± {@value #PLAUSIBLE_RANGE_MARGIN_SD} × {@code sd} lies inside {@code plausibleRange} (both
     * bounds included), computed exactly.
     */
    static boolean targetsFit(NumericRanges.Range plausibleRange, BigDecimal mean, BigDecimal sd) {
        BigDecimal margin = sd.multiply(BigDecimal.valueOf(PLAUSIBLE_RANGE_MARGIN_SD));
        return plausibleRange.contains(mean.subtract(margin)) && plausibleRange.contains(mean.add(margin));
    }

    /**
     * Every QC-configured test the current scope can see, ordered by department code, then in file order.
     *
     * @throws IllegalStateException with no access scope (fail closed) or before the configuration is loaded
     */
    List<QcTest> findAll();

    /**
     * One test's QC configuration, if the current scope can see the department and the department's file has a QC
     * entry for {@code testCode}; the same access rule as {@link #findAll()}, without building every other test's
     * (Codex review of S3.13 U4a, part 1: QC entry and the QC lots lookup need one test only).
     *
     * @throws IllegalStateException with no access scope (fail closed) or before the configuration is loaded
     */
    Optional<QcTest> find(UUID departmentId, String testCode);

    /** One test's QC configuration: {@link NumericQc}, {@link KitQc} or {@link LimitQc}. */
    sealed interface QcTest permits NumericQc, KitQc, LimitQc {

        UUID departmentId();

        String departmentCode();

        /** {@code test_definition.id}. */
        UUID testDefinitionId();

        String testCode();
    }

    /**
     * Control levels of a numeric test.
     *
     * @param unit the test's unit (the control targets are in it)
     * @param displayDecimals the test's display precision
     * @param plausibleRange the {@code minimum} and {@code maximum} of the value field in the test's current form
     *     version (S2.16): QC entry refuses a reading outside it; every level's target mean ±
     *     {@value #PLAUSIBLE_RANGE_MARGIN_SD} SD lies inside it (checked at startup)
     * @param levels ordered by level
     */
    record NumericQc(
            UUID departmentId,
            String departmentCode,
            UUID testDefinitionId,
            String testCode,
            String unit,
            int displayDecimals,
            NumericRanges.Range plausibleRange,
            List<ControlLevel> levels)
            implements QcTest {

        public NumericQc {
            Objects.requireNonNull(plausibleRange, "plausibleRange");
            levels = List.copyOf(levels);
        }
    }

    /**
     * One control level and the lot currently in use for it.
     *
     * @param level 1-9
     * @param lot manufacturer lot number, e.g. {@code GLU-L2-2611}
     * @param mean target mean in the test's unit
     * @param sd target standard deviation in the test's unit, greater than 0
     */
    record ControlLevel(int level, String lot, BigDecimal mean, BigDecimal sd) {

        public ControlLevel {
            Objects.requireNonNull(lot, "lot");
            Objects.requireNonNull(mean, "mean");
            Objects.requireNonNull(sd, "sd");
        }
    }

    /**
     * Kit controls of a qualitative test.
     *
     * @param controls in file order
     */
    record KitQc(
            UUID departmentId, String departmentCode, UUID testDefinitionId, String testCode, List<KitControl> controls)
            implements QcTest {

        public KitQc {
            controls = List.copyOf(controls);
        }
    }

    /**
     * One kit control.
     *
     * @param name e.g. {@code Positive control}
     * @param expected the interpretation code it must read, e.g. {@code POS}
     */
    record KitControl(String name, String expected) {}

    /**
     * Limit controls of a qualitative test (S3.13 U4a, D107): control levels read as a number, each judged against one
     * fixed, one-sided kit limit, with no target mean or SD (the HIV Ag/Ab ELISA's optical densities).
     *
     * @param unit {@code x-unit} of the value field in the test's current form version, e.g. {@code OD}; the test itself
     *     has no unit (it is qualitative), so the unit lives on the limit controls only
     * @param displayDecimals {@code x-decimals} of that value field
     * @param plausibleRange the value field's {@code minimum} and {@code maximum}: QC entry refuses a reading outside it,
     *     and every limit lies strictly inside it (checked at startup)
     * @param controls ordered by level
     */
    record LimitQc(
            UUID departmentId,
            String departmentCode,
            UUID testDefinitionId,
            String testCode,
            String unit,
            int displayDecimals,
            NumericRanges.Range plausibleRange,
            List<LimitControl> controls)
            implements QcTest {

        public LimitQc {
            Objects.requireNonNull(unit, "unit");
            Objects.requireNonNull(plausibleRange, "plausibleRange");
            controls = List.copyOf(controls);
        }
    }

    /**
     * One limit control and its kit limit.
     *
     * @param level 1-9, unique within the test
     * @param name e.g. {@code Antigen positive control}, unique within the test
     * @param lot manufacturer lot number; one kit lot may serve every level, e.g. {@code HIVE-2611}
     * @param side which side of the limit a valid reading lies on
     * @param limit the kit limit in the value field's unit, compared exactly
     */
    record LimitControl(int level, String name, String lot, Side side, BigDecimal limit) {

        public LimitControl {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(lot, "lot");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(limit, "limit");
        }
    }

    /**
     * The side of a kit limit: a reading is valid only strictly below a {@code BELOW} limit and strictly above an
     * {@code ABOVE} limit (a reading on the limit is outside it).
     */
    enum Side {
        BELOW,
        ABOVE
    }
}
