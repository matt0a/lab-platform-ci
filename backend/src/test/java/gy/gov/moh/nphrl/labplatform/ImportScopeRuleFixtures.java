package gy.gov.moh.nphrl.labplatform;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Planted classes for {@code imports.internal.ImportScopeRuleTest} (main-application plan 5c, Erratum 2, E63; built in
 * S5.10g by Erratum 4, E102 New (14)): never part of the application, never a bean. The statement is harmless and names
 * no table of the imports module, so no other rule meets it.
 */
public final class ImportScopeRuleFixtures {

    private ImportScopeRuleFixtures() {}

    /** A statement method that checks nothing: the rule must report {@link #readsWithoutTheScope}. */
    public static final class UncheckedStatement {

        private final JdbcClient jdbc;

        public UncheckedStatement(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        public int readsWithoutTheScope() {
            return jdbc.sql("SELECT 1").query(Integer.class).single();
        }

        /** No statement: the rule must not report it. */
        public int noStatement() {
            return 1;
        }
    }
}
