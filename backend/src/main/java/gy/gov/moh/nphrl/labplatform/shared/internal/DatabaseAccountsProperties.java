package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the database accounts (main-application plan, step M4.2; section 5d, part (d)).
 *
 * @param appRole {@code labplatform.db.app-role}, empty by default: the name of the database group role (no login)
 *     that every runtime login inherits, to which the audit log's append-only migration grants the runtime rights.
 *     {@link DatabaseAccountsConfiguration} hands the checked value to Flyway as the placeholder {@code app_role}, and
 *     Flyway pastes it into the migration as text inside a string literal, so this check is the defence against
 *     injection; the migration checks it again only for well-formed wrong names and then uses it only as a quoted
 *     identifier ({@code format('%I')}). Empty means one account: the migration's grants are
 *     skipped. A value that is not a plain role name ({@value #ROLE_NAME}), or that PostgreSQL reads as something other
 *     than one ordinary role ({@code public}, which a {@code GRANT} takes as {@code PUBLIC}, every role; {@code none};
 *     a name starting {@code pg_}, reserved for PostgreSQL's predefined roles), is refused at binding with a fixed text
 *     that never repeats the value.
 */
@ConfigurationProperties("labplatform.db")
record DatabaseAccountsProperties(String appRole) {

    /** A plain PostgreSQL role name: lower case letters, digits and underscores, at most 63 characters. */
    static final String ROLE_NAME = "^[a-z_][a-z0-9_]{0,62}$";

    /** Names a role specification gives another meaning: {@code public} is every role, {@code none} is reserved. */
    static final Set<String> NOT_A_ROLE = Set.of("public", "none");

    /** The prefix of PostgreSQL's own roles, which a migration must never grant to. */
    static final String PREDEFINED_PREFIX = "pg_";

    static final String INVALID_APP_ROLE = "labplatform.db.app-role must be empty or a plain role name: lower case"
            + " letters, digits and underscores, starting with a letter or an underscore, at most 63 characters, and"
            + " neither public, none nor a name starting pg_.";

    private static final Pattern ROLE_NAME_PATTERN = Pattern.compile(ROLE_NAME);

    DatabaseAccountsProperties {
        if (appRole == null) {
            appRole = "";
        }
        if (!appRole.isEmpty()
                && (!ROLE_NAME_PATTERN.matcher(appRole).matches()
                        || NOT_A_ROLE.contains(appRole)
                        || appRole.startsWith(PREDEFINED_PREFIX))) {
            throw new IllegalArgumentException(INVALID_APP_ROLE);
        }
    }
}
