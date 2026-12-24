package gy.gov.moh.nphrl.labplatform.jobs.internal;

/**
 * Startup failure: the daily purge of finished jobs is switched off ({@code labplatform.jobs.purge-cron=-}) outside the
 * {@code test} and the {@code ci} profile, each alone (Amendment 18). The message is the fixed refusal and its action
 * ({@link PurgeSwitchGuard#SWITCH_REFUSED}, {@link PurgeSwitchGuard#SWITCH_REFUSED_ACTION}); nothing from the
 * environment is part of it. Reported by {@link PurgeSwitchRefusedFailureAnalyzer}.
 */
final class PurgeSwitchRefusedException extends IllegalStateException {

    PurgeSwitchRefusedException() {
        super(PurgeSwitchGuard.SWITCH_REFUSED + " " + PurgeSwitchGuard.SWITCH_REFUSED_ACTION);
    }
}
