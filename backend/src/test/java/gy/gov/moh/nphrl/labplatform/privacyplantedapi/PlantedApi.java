package gy.gov.moh.nphrl.labplatform.privacyplantedapi;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule for nested API types (code review round 1 of unit M4-C2,
 * finding 2), in a test-only package of their own: no handler and no writer reaches any of them; another package uses
 * the public ones ({@code privacyplantedconsumer.PlantedApiConsumer}). Never instantiated.
 */
public final class PlantedApi {

    private PlantedApi() {}

    /** Codex's probe: a public nested summary with a raw count, used outside its package: refused. */
    public record Summary(long count) {}

    /** The control: public and nested, with a shown count. */
    public record ShownSummary(ShownCount count) {}

    /** A nested type inside a nested type, both public: refused. */
    public static final class Level1 {

        private Level1() {}

        public record Level2(long count) {}
    }

    /** Package-private: code outside the package cannot name it, so it is no root. */
    record PackageSummary(long count) {}

    /** Private: no root. */
    private record PrivateSummary(long count) {}

    /** Public, but inside a package-private class: no root. */
    static final class Hidden {

        private Hidden() {}

        public record Inside(long count) {}
    }

    /** Keeps the private record referenced. */
    static int privateCount() {
        return (int) new PrivateSummary(0).count();
    }
}
