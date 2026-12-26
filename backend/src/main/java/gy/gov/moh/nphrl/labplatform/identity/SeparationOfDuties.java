package gy.gov.moh.nphrl.labplatform.identity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The separation-of-duties rules of main-application plan M3.5, plan (f), as they apply at request time: a user whose
 * grants break a rule gets <em>neither</em> side of it (fail closed), whatever the grants say. Grant changes refuse a
 * grant set that breaks a rule (409, M3.32) with {@link #broken}; this class is what still holds if a set gets past
 * that (an old grant, a hand-made database row).
 *
 * <ul>
 *   <li>{@link Rule#ADMINISTRATION_AND_LAB_DATA_WRITES} (D36, "whoever manages accounts cannot create records"): a user
 *       who holds {@link Permission#USER_ADMIN} (through an all-departments grant; a department grant never gives it)
 *       and any {@linkplain #LAB_DATA_WRITES lab-data write} in any grant loses {@code USER_ADMIN} and every lab-data
 *       write. Reads stay.
 *   <li>{@link Rule#IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ} (D40): a user who holds
 *       {@link Permission#IDENTITY_STORE_READ} and {@link Permission#RESULT_READ} through an all-departments grant loses
 *       {@code IDENTITY_STORE_READ} and the all-departments grants' {@code RESULT_READ}. {@code RESULT_READ} from a
 *       department grant is not part of the rule and stays.
 * </ul>
 *
 * <p>Both rules are judged on what the grants can give at all ({@link AccessContext#usable}: no {@code GLOBAL_ONLY}
 * permission from a department grant, no {@code DEPARTMENT_ONLY} one from an all-departments grant), and on the same
 * input, so the order of the rules does not matter. A department grant keeps {@code IDENTIFIED_VIEW} here
 * ({@code usable(grant, true)}): it is in no rule, and {@link AccessContext#forUser} then gives it only where the
 * grant's department switches the identified view on (main-application plan M3.8). Each broken rule writes one fixed
 * warning naming the rule's decision only: never a user, a username, a grant or a department.
 */
public final class SeparationOfDuties {

    private static final Logger log = LoggerFactory.getLogger(SeparationOfDuties.class);

    /**
     * The fixed warning, with the rule's decision ({@code D36}, {@code D40}) as its only argument. Public so tests
     * assert the exact text.
     */
    public static final String WARNING = "A user's grants break separation-of-duties rule {}; both sides are withheld.";

    /**
     * The laboratory-data writes that an account administrator may not hold (D36; V10 took the first four from the
     * Admin, M3.4 adds {@link Permission#RESULT_VERIFY}; plan Amendment 23 (D225, D231) adds {@code QC_SIGN_OFF} and
     * {@code QC_CORRECTIVE_ACTION_FINAL} with their migration in step M3.17a). Stage 5 adds {@link Permission#IMPORT_LOAD}
     * and {@link Permission#IMPORT_ACCEPT} (plan section 5c (i), errata E50 and E51): both are department-only, so only a
     * department grant of either makes the D36 conflict; an all-departments grant of either gives nothing and so makes
     * none (D36 is judged on the grants as they can be used).
     */
    public static final Set<Permission> LAB_DATA_WRITES = Collections.unmodifiableSet(EnumSet.of(
            Permission.SAMPLE_REGISTER,
            Permission.RESULT_ENTER,
            Permission.QC_ENTER,
            Permission.QC_CORRECTIVE_ACTION,
            Permission.RESULT_VERIFY,
            Permission.IMPORT_LOAD,
            Permission.IMPORT_ACCEPT));

    /** A separation-of-duties rule, by the decision it implements. */
    public enum Rule {
        /** D36: user administration and laboratory-data writes are never held together. */
        ADMINISTRATION_AND_LAB_DATA_WRITES("D36"),
        /** D40: the patient identity store and an all-departments result read are never held together. */
        IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ("D40");

        private final String decision;

        Rule(String decision) {
            this.decision = decision;
        }

        /** The decision this rule implements, e.g. {@code D36}: the only thing the warning names. */
        public String decision() {
            return decision;
        }
    }

    private SeparationOfDuties() {}

    /**
     * The rules {@code grants} break, judged as {@link AccessContext#forUser} judges them. Logs nothing: also for the
     * grant-time check (M3.32), which refuses the change instead.
     */
    public static Set<Rule> broken(Collection<AccessContext.Grant> grants) {
        Objects.requireNonNull(grants, "grants");
        boolean userAdmin = false;
        boolean labDataWrite = false;
        boolean identityStore = false;
        boolean allDepartmentsResultRead = false;
        for (AccessContext.Grant grant : grants) {
            boolean allDepartments = grant.departmentId() == null;
            EnumSet<Permission> usable = AccessContext.usable(grant, true);
            userAdmin |= allDepartments && usable.contains(Permission.USER_ADMIN);
            labDataWrite |= !Collections.disjoint(usable, LAB_DATA_WRITES);
            identityStore |= usable.contains(Permission.IDENTITY_STORE_READ);
            allDepartmentsResultRead |= allDepartments && usable.contains(Permission.RESULT_READ);
        }
        EnumSet<Rule> rules = EnumSet.noneOf(Rule.class);
        if (userAdmin && labDataWrite) {
            rules.add(Rule.ADMINISTRATION_AND_LAB_DATA_WRITES);
        }
        if (identityStore && allDepartmentsResultRead) {
            rules.add(Rule.IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ);
        }
        return Collections.unmodifiableSet(rules);
    }

    /**
     * {@code grants} with both sides of every broken rule removed, each grant reduced to what it can give
     * ({@link AccessContext#usable}); one fixed warning per broken rule. What {@link AccessContext#forUser} builds a
     * user's context from.
     */
    static List<AccessContext.Grant> enforce(Collection<AccessContext.Grant> grants) {
        Set<Rule> rules = broken(grants);
        for (Rule rule : rules) {
            log.warn(WARNING, rule.decision());
        }
        return withoutConflicts(grants, rules);
    }

    /** {@code grants} reduced to what they can give, without both sides of each of {@code rules}. Logs nothing. */
    static List<AccessContext.Grant> withoutConflicts(Collection<AccessContext.Grant> grants, Set<Rule> rules) {
        List<AccessContext.Grant> result = new ArrayList<>(grants.size());
        for (AccessContext.Grant grant : grants) {
            boolean allDepartments = grant.departmentId() == null;
            EnumSet<Permission> kept = AccessContext.usable(grant, true);
            if (rules.contains(Rule.ADMINISTRATION_AND_LAB_DATA_WRITES)) {
                kept.remove(Permission.USER_ADMIN);
                kept.removeAll(LAB_DATA_WRITES);
            }
            if (rules.contains(Rule.IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ)) {
                kept.remove(Permission.IDENTITY_STORE_READ);
                if (allDepartments) {
                    kept.remove(Permission.RESULT_READ);
                }
            }
            result.add(new AccessContext.Grant(grant.departmentId(), kept));
        }
        return result;
    }
}
