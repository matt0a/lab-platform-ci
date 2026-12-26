package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** Conversion between {@link ResultFlag} sets and the {@code flags text[]} columns. */
final class FlagColumns {

    private FlagColumns() {}

    /** The stored array: flag names in declaration order, without duplicates. */
    static String[] toColumn(Set<ResultFlag> flags) {
        return flags.stream().sorted().map(Enum::name).toArray(String[]::new);
    }

    /** The flags of a stored array, as an unmodifiable set. */
    static Set<ResultFlag> fromColumn(String[] column) {
        EnumSet<ResultFlag> flags = EnumSet.noneOf(ResultFlag.class);
        if (column != null) {
            Arrays.stream(column).map(ResultFlag::valueOf).forEach(flags::add);
        }
        return Collections.unmodifiableSet(flags);
    }
}
