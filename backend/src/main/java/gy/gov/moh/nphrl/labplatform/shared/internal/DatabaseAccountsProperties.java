package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the database accounts (main-application plan, step M4.2; section 5d, part (d)).
 *
 * @param appRole {@code labplatform.db.app-role}, empty by default: the name of the database group role (no login)
 *     that every runtime login inherits, to which the audit log's append-only migration grants the runtime rights.
 *     {@code application.yaml} hands it to Flyway as the placeholder {@code app_role}. Empty means one account: the
 *     migration's grants are skipped. A value that is not a plain role name ({@value #ROLE_NAME}) is refused at
 *     binding with a fixed text that never repeats the value. Until step M4.4 orders this check before Flyway, the name
 *     reaches SQL only as a quoted identifier ({@code format('%I')}), and only the test containers set it.
 */
@ConfigurationProperties("labplatform.db")
record DatabaseAccountsProperties(String appRole) {

    /** A plain PostgreSQL role name: lower case letters, digits and underscores, at most 63 characters. */
    static final String ROLE_NAME = "^[a-z_][a-z0-9_]{0,62}$";

    static final String INVALID_APP_ROLE = "labplatform.db.app-role must be empty or a plain role name: lower case"
            + " letters, digits and underscores, starting with a letter or an underscore, at most 63 characters.";

    private static final Pattern ROLE_NAME_PATTERN = Pattern.compile(ROLE_NAME);

    DatabaseAccountsProperties {
        if (appRole == null) {
            appRole = "";
        }
        if (!appRole.isEmpty() && !ROLE_NAME_PATTERN.matcher(appRole).matches()) {
            throw new IllegalArgumentException(INVALID_APP_ROLE);
        }
    }
}
