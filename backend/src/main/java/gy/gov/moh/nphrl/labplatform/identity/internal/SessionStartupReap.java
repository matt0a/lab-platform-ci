package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.Reaped;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * The reaper's run at startup (main-application plan M3.10, section 5a (c)): sessions whose deadlines passed while no
 * application ran are ended and audited, one {@code SIGNED_OUT} row each, before the web server takes its first request.
 * A {@link SmartInitializingSingleton}: it runs once every singleton exists (the database migrated, the audit listener
 * ready), before the web server starts, and lazy initialisation never postpones it (Amendment 21). The reaper's schedule
 * comes in M3.13. One fixed log line with counts only.
 */
@Component
class SessionStartupReap implements SmartInitializingSingleton {

    static final String LINE = "Sessions at startup: {} ended past a deadline, {} ended rows deleted";

    private static final Logger log = LoggerFactory.getLogger(SessionStartupReap.class);

    private final SessionService sessions;
    private final SessionClock clock;

    SessionStartupReap(SessionService sessions, SessionClock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Reaped reaped = sessions.reap(clock.now());
        log.info(LINE, reaped.ended(), reaped.deleted());
    }
}
