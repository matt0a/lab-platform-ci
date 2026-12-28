package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.hibernate.Filter;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link DepartmentFilterBinder}'s {@code afterBegin} never throws (main-application plan M3.11c, Errata E10): with
 * Mockito doubles, a {@code Session} whose {@code unwrap}, {@code enableFilter} or {@code disableFilter} throws, and an
 * {@code enableFilter} that returns a {@link Filter} whose {@code setParameterList} throws. In each case no exception
 * leaves {@code afterBegin} and one fixed WARN line is written, with no exception text. No production seam is added to
 * plant these failures (E10).
 *
 * <p>That the session is then fail-closed is the reading of Hibernate 7.4.18.Final (the version Spring Boot 4.1.4
 * manages) recorded in E10 and in the binder's Javadoc: {@code enableFilter} replaces the auto-enabled filter with a new
 * one with no argument ({@code AbstractSharedSessionContract} 1778-1783, {@code LoadQueryInfluencers} 183-190);
 * {@code FilterImpl.setParameterList} checks before it stores anything (134-156); a filter with no argument falls back
 * to its definition's resolver ({@code FilterImpl.validate} 190-209), {@link DepartmentFilter.FailClosed}, which throws;
 * a failed {@code disableFilter} removed nothing ({@code LoadQueryInfluencers} 192-196).
 */
class DepartmentFilterBinderTest {

    private final EntityManagerFactory factory = mock(EntityManagerFactory.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final Session session = mock(Session.class);
    private final DepartmentFilterBinder binder = new DepartmentFilterBinder(provider(factory));
    private final TransactionExecution begun = new SimpleTransactionStatus(true);

    private final Logger logger = (Logger) LoggerFactory.getLogger(DepartmentFilterBinder.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level previous;

    @BeforeEach
    void bindTheEntityManager() {
        TransactionSynchronizationManager.bindResource(factory, new EntityManagerHolder(entityManager));
        when(entityManager.unwrap(Session.class)).thenReturn(session);
        previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void unbind() {
        logger.detachAppender(appender);
        logger.setLevel(previous);
        TransactionSynchronizationManager.unbindResourceIfPossible(factory);
    }

    /**
     * The positive control: a user scope binds its allowed list (here none, so {@code NO_DEPARTMENT}), and nothing is
     * written.
     */
    @Test
    void aUserScopeBindsItsAllowedListAndWritesNothing() {
        Filter filter = mock(Filter.class);
        when(session.enableFilter(DepartmentFilter.NAME)).thenReturn(filter);

        inUserScope(() -> binder.afterBegin(begun, null));

        verify(filter).setParameterList(eq(DepartmentFilter.PARAMETER), eq((Collection<?>)
                List.of(DepartmentFilter.NO_DEPARTMENT)));
        assertThat(appender.list).isEmpty();
    }

    @Test
    void anUnwrapThatThrowsLeavesNothingButOneFixedLine() {
        when(entityManager.unwrap(Session.class)).thenThrow(new IllegalStateException("SENTINEL-test-only"));

        inUserScope(this::afterBeginDoesNotThrow);

        assertOneFixedLine();
    }

    @Test
    void anEnableFilterThatThrowsLeavesNothingButOneFixedLine() {
        when(session.enableFilter(anyString())).thenThrow(new IllegalStateException("SENTINEL-test-only"));

        inUserScope(this::afterBeginDoesNotThrow);

        assertOneFixedLine();
    }

    @Test
    void aSetParameterListThatThrowsLeavesNothingButOneFixedLine() {
        Filter filter = mock(Filter.class);
        when(session.enableFilter(DepartmentFilter.NAME)).thenReturn(filter);
        when(filter.setParameterList(anyString(), any(Collection.class)))
                .thenThrow(new IllegalArgumentException("SENTINEL-test-only"));

        inUserScope(this::afterBeginDoesNotThrow);

        assertOneFixedLine();
    }

    @Test
    void aDisableFilterThatThrowsLeavesNothingButOneFixedLine() {
        doThrow(new IllegalStateException("SENTINEL-test-only")).when(session).disableFilter(anyString());

        // A system scope disables the filter rather than binding it.
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope("filter-binder-test")) {
            afterBeginDoesNotThrow();
        }

        assertOneFixedLine();
    }

    private void afterBeginDoesNotThrow() {
        assertThatCode(() -> binder.afterBegin(begun, null)).doesNotThrowAnyException();
    }

    private void assertOneFixedLine() {
        assertThat(appender.list).hasSize(1);
        ILoggingEvent line = appender.list.getFirst();
        assertThat(line.getLevel()).isEqualTo(Level.WARN);
        assertThat(line.getFormattedMessage()).isEqualTo(DepartmentFilterBinder.BIND_FAILED);
        assertThat(line.getThrowableProxy()).isNull();
        assertThat(line.getFormattedMessage()).doesNotContain("SENTINEL").doesNotContain("Exception");
    }

    private static void inUserScope(Runnable work) {
        AccessContext context = AccessContext.forUser(UUID.randomUUID(), List.of(), DepartmentCatalog.EMPTY);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            work.run();
        }
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<EntityManagerFactory> provider(EntityManagerFactory factory) {
        ObjectProvider<EntityManagerFactory> provider = mock(ObjectProvider.class);
        when(provider.getIfUnique()).thenReturn(factory);
        return provider;
    }
}
