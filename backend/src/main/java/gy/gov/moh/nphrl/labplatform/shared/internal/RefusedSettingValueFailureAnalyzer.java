package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.core.annotation.Order;

/**
 * A setting refused by an {@link InvalidConfigurationPropertyValueException} is reported by its name only (plan M2.6w,
 * Amendment 26). Spring Boot's own {@code InvalidConfigurationPropertyValueFailureAnalyzer} prints the value and the
 * reason, and finds the setting's origins through the {@code Environment}, which this keeps out: no origin is printed.
 * A class of its own because an {@code AbstractFailureAnalyzer} takes one exception type
 * ({@link RefusedSettingFailureAnalyzer} answers a {@code BindException}). Never printed: the value, the reason.
 */
@Order(FailureAnalyzerOrder.REFUSED_SETTING)
class RefusedSettingValueFailureAnalyzer extends AbstractFailureAnalyzer<InvalidConfigurationPropertyValueException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidConfigurationPropertyValueException cause) {
        return new FailureAnalysis(
                "The setting '" + cause.getName() + "' was refused; the value is not shown here.",
                RefusedSettingFailureAnalyzer.ACTION,
                cause);
    }
}
