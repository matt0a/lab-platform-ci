package gy.gov.moh.nphrl.labplatform.privacyplantedround2.inherited;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule, code review round 2 of unit M4-C2, finding 4: a public API
 * interface's inherited methods, abstract and default, bound through the declaring interface's environment, to any
 * depth; an inherited method whose variable nothing binds, and a generic method, reported unresolved; a default method
 * inherited by a record, refused. Controls: the same interfaces bound to the shown summary. Never implemented.
 */
public final class PlantedInherited {

    private PlantedInherited() {}

    /** A raw count, through an inherited abstract method. */
    record RawSummary(long count) {}

    /** A raw count, through an inherited default method. */
    record RawDefault(long count) {}

    /** A raw count, through a method inherited two levels up. */
    record RawDeep(long count) {}

    /** The control's summary. */
    record ShownSummary(ShownCount count) {}

    /** Not a root (package-private): reached only through its children's methods. */
    interface Parent<T> {
        T summary();
    }

    /** A default method's answer. */
    interface WithDefault<T> {
        default T first() {
            return null;
        }
    }

    /** One level between. */
    interface Middle<U> extends Parent<U> {}

    /** Codex's probe: the inherited abstract method answers a raw summary. */
    public interface ChildRaw extends Parent<RawSummary> {}

    /** The control. */
    public interface ChildShown extends Parent<ShownSummary> {}

    /** The inherited default method answers a raw summary. */
    public interface DefaultRaw extends WithDefault<RawDefault> {}

    /** The control. */
    public interface DefaultShown extends WithDefault<ShownSummary> {}

    /** Two levels up. */
    public interface TwoLevelsRaw extends Middle<RawDeep> {}

    /** Nothing binds {@code Parent}'s variable. */
    @SuppressWarnings("rawtypes")
    public interface Unbound extends Parent {}

    /** A generic method: its variable is bound only by each caller. */
    public interface GenericMethod {
        <T> T find(Class<T> type);
    }

    /** A record inheriting a default method. */
    record DefaultOnRecord(ShownCount count) implements WithDefault<RawSummary> {}

    /** Reaches the record. */
    public interface HoldsDefaultOnRecord {
        DefaultOnRecord value();
    }
}
