package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses the start of an installation that does not state, or contradicts itself about, whether it holds real or
 * synthetic data (main-application plan, section 5d, step M4.31b): it applies {@link InstallationData}'s rule by
 * constructing one from the environment, and keeps nothing.
 *
 * <p><b>When it runs.</b> A {@link BeanFactoryPostProcessor}, ordered first, as the identity mode's guard is and for its
 * reason: Spring runs every one of them before any singleton is created, so a refused start opens no database
 * connection and migrates nothing, and lazy initialisation cannot postpone the check. {@link InstallationData} is also
 * a bean, the answer for the code that asks; its constructor would refuse the same starts, but only when Spring comes
 * to build it, which can be after the migrations. A start that breaks this rule and the identity mode's may be answered
 * by either guard; both refuse before the database. In dev and demo, Spring Boot's Docker Compose support may already
 * have started the local database's container by then (its listener answers the event before the refresh); a refused
 * start still migrates nothing in it.
 *
 * <p>A refusal is an {@link InstallationRefusedException}, reported by {@link InstallationRefusedFailureAnalyzer}.
 */
@Component
public class InstallationGuard implements BeanFactoryPostProcessor, EnvironmentAware, PriorityOrdered {

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        new InstallationData(environment);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
