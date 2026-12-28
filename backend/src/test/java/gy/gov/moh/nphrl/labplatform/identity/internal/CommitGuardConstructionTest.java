package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaCodeUnitReference;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The construction of the commit guard's {@code afterBegin} is pinned (main-application plan M3.11c, Errata E4 with
 * Errata 3, X32, and Errata 4, X73): every call that {@code afterBegin} and the private methods it reaches make is
 * listed here, exactly. With nothing but thread-local reads, the transaction's flags, one allocation and the
 * registration, nothing in it can throw in production (E4's reading); a call added later, such as a bean lookup or a
 * database read, turns this test red. The catch around that work is a second line ({@code AdmittedRequestCommitGuardTest},
 * {@code CommitGuardRegistrationFailureIT}).
 *
 * <p>Pinned besides: the production constructor hands the registration function
 * {@code TransactionSynchronizationManager::registerSynchronization} and nothing else (the test seam's other
 * constructor is the only one that takes another); the listener's own {@code beforeCommit} reaches only the coverage
 * decision, the registration lookup and the refusal; and the synchronisation's {@code beforeCommit} calls the check and
 * nothing else, with no try block around it, so nothing catches the check's failure there and lets the commit go on
 * (X73).
 *
 * <p>The boxing calls ({@code Boolean.valueOf} in the scope lambda's answer, {@code Boolean.booleanValue} on
 * {@code orElse}'s) are the compiler's (X32 allows entries of that kind, each named in the step's evidence); ArchUnit
 * attributes the lambda's calls to the method that declares it, so {@code AccessContext.scope()} is listed under
 * {@code inUserScope}.
 */
class CommitGuardConstructionTest {

    private static final String GUARD = AdmittedRequestCommitGuard.class.getName();
    private static final String CHECK = GUARD + "$Check";

    private static final JavaClass GUARD_CLASS = new ClassFileImporter().importClass(AdmittedRequestCommitGuard.class);
    private static final JavaClass CHECK_CLASS = new ClassFileImporter()
            .importPackagesOf(AdmittedRequestCommitGuard.class)
            .get(CHECK);

    @Test
    void afterBeginCallsExactlyThePinnedList() {
        assertThat(callsOf(GUARD_CLASS, "afterBegin"))
                .containsExactlyInAnyOrder(
                        GUARD + ".coveredAdmission",
                        "java.util.function.Consumer.accept",
                        CHECK + ".<init>",
                        "org.slf4j.Logger.warn");
        assertThat(referencesOf(GUARD_CLASS, "afterBegin")).isEmpty();
    }

    @Test
    void theCoverageDecisionCallsExactlyThePinnedList() {
        assertThat(callsOf(GUARD_CLASS, "coveredAdmission"))
                .containsExactlyInAnyOrder(
                        "org.springframework.transaction.TransactionExecution.isNewTransaction",
                        "org.springframework.transaction.TransactionExecution.isReadOnly",
                        SessionTransactionMarker.class.getName() + ".active",
                        AdmittedRequests.class.getName() + ".current",
                        GUARD + ".inUserScope");
        assertThat(callsOf(GUARD_CLASS, "inUserScope"))
                .containsExactlyInAnyOrder(
                        "gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder.current",
                        "java.util.Optional.map",
                        "java.util.Optional.orElse",
                        "gy.gov.moh.nphrl.labplatform.identity.AccessContext.scope",
                        "java.lang.Boolean.valueOf",
                        "java.lang.Boolean.booleanValue");
        assertThat(referencesOf(GUARD_CLASS, "coveredAdmission")).isEmpty();
        assertThat(referencesOf(GUARD_CLASS, "inUserScope")).isEmpty();
    }

    @Test
    void theProductionConstructorHandsTheManagersRegistration() {
        List<JavaCodeUnit> production = GUARD_CLASS.getConstructors().stream()
                .filter(constructor -> constructor.getRawParameterTypes().size() == 4)
                .map(JavaCodeUnit.class::cast)
                .toList();
        assertThat(production).hasSize(1);
        assertThat(names(production.getFirst().getCallsFromSelf())).containsExactly(GUARD + ".<init>");
        assertThat(names(production.getFirst().getCodeUnitReferencesFromSelf()))
                .containsExactly("org.springframework.transaction.support.TransactionSynchronizationManager"
                        + ".registerSynchronization");
        assertThat(GUARD_CLASS.getConstructors())
                .as("the production constructor and the seam")
                .hasSize(2);
    }

    @Test
    void theListenersOwnCommitCheckReachesOnlyTheDecisionTheLookupAndTheRefusal() {
        assertThat(callsOf(GUARD_CLASS, "beforeCommit"))
                .containsExactlyInAnyOrder(
                        GUARD + ".coveredAdmission",
                        GUARD + ".checkRegistered",
                        "gy.gov.moh.nphrl.labplatform.shared.RequestTooSlowException.<init>");
        assertThat(callsOf(GUARD_CLASS, "checkRegistered"))
                .containsExactlyInAnyOrder(
                        "org.springframework.transaction.support.TransactionSynchronizationManager"
                                + ".isSynchronizationActive",
                        "org.springframework.transaction.support.TransactionSynchronizationManager"
                                + ".getSynchronizations",
                        "java.util.List.iterator",
                        "java.util.Iterator.hasNext",
                        "java.util.Iterator.next");
        assertThat(codeUnit(GUARD_CLASS, "beforeCommit").getTryCatchBlocks()).isEmpty();
    }

    @Test
    void theSynchronisationsCommitCheckCallsTheCheckWithNothingAroundIt() {
        JavaCodeUnit beforeCommit = codeUnit(CHECK_CLASS, "beforeCommit");
        // Code review of unit M3-U4a, round 1, finding 6: the pending JPA writes are flushed first, then checked.
        assertThat(names(beforeCommit.getCallsFromSelf()))
                .containsExactlyInAnyOrder(GUARD + ".flushPendingWrites", GUARD + ".check");
        assertThat(beforeCommit.getTryCatchBlocks())
                .as("no catch around the check (X73)")
                .isEmpty();
        // The flush's one catch translates and throws; nothing is caught and kept.
        JavaCodeUnit flush = codeUnit(GUARD_CLASS, "flushPendingWrites");
        // Pinned exactly (the code confirm round's suggestion 3): the bound resources, the flush, and the dialect's
        // translation; nothing that could catch and keep, nothing that reaches the check.
        assertThat(names(flush.getCallsFromSelf()))
                .containsExactlyInAnyOrder(
                        "org.springframework.transaction.support.TransactionSynchronizationManager.getResourceMap",
                        "java.util.Map.entrySet",
                        "java.util.Set.iterator",
                        "java.util.Iterator.hasNext",
                        "java.util.Iterator.next",
                        "java.util.Map$Entry.getValue",
                        "java.util.Map$Entry.getKey",
                        "org.springframework.orm.jpa.EntityManagerHolder.getEntityManager",
                        "jakarta.persistence.EntityManager.flush",
                        "org.springframework.orm.jpa.EntityManagerFactoryInfo.getJpaDialect",
                        "org.springframework.dao.support.DataAccessUtils.translateIfNecessary");
    }

    /** {@code owner.method}'s calls (methods and constructors), each as {@code Owner.name}. */
    private static Set<String> callsOf(JavaClass owner, String method) {
        return names(codeUnit(owner, method).getCallsFromSelf());
    }

    private static Set<String> referencesOf(JavaClass owner, String method) {
        return names(codeUnit(owner, method).getCodeUnitReferencesFromSelf());
    }

    /** The one code unit of {@code owner} named {@code method} (no overloads exist for the names asked). */
    private static JavaCodeUnit codeUnit(JavaClass owner, String method) {
        List<JavaCodeUnit> found = owner.getCodeUnits().stream()
                .filter(unit -> unit.getName().equals(method))
                .toList();
        assertThat(found).as(owner.getSimpleName() + "." + method).hasSize(1);
        return found.getFirst();
    }

    private static Set<String> names(Set<? extends Object> accesses) {
        Set<String> names = new TreeSet<>();
        for (Object access : accesses) {
            if (access instanceof JavaCall<?> call) {
                names.add(call.getTargetOwner().getName() + "." + call.getName());
            } else if (access instanceof JavaCodeUnitReference<?> reference) {
                names.add(reference.getTargetOwner().getName() + "." + reference.getName());
            }
        }
        return names;
    }
}
