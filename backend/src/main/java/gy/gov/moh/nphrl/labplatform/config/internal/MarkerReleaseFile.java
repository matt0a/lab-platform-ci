package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The entries of a markers release file (main-application plan, stage 6, 5e (c) as Erratum 1, E6 defines the file;
 * step M6.4), as the markers projection ({@link MarkerProjection}) reads them. The file's shape is checked once, by
 * M6.1's markers parser ({@link ReferenceReleaseReader#markers}), which this parse calls first, so there is one
 * definition of the format and its messages.
 */
final class MarkerReleaseFile {

    private MarkerReleaseFile() {}

    /**
     * One marker of a release.
     *
     * @param eligibleGroups the organism group codes it applies to in this release, in file order
     */
    record MarkerEntry(String code, String label, String standardName, List<String> eligibleGroups, boolean active) {

        MarkerEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(standardName, "standardName");
            eligibleGroups = List.copyOf(eligibleGroups);
        }
    }

    /**
     * The release's markers in file order, after M6.1's parser has checked the file.
     *
     * @throws ConfigLoadException with the markers parser's message for a file of the wrong shape
     */
    static List<MarkerEntry> parse(JsonNode root, String path) {
        ReferenceReleaseReader.markers(root, path);
        List<MarkerEntry> markers = new ArrayList<>();
        for (JsonNode entry : root.path("markers")) {
            List<String> groups = new ArrayList<>();
            entry.get("eligibleGroups").forEach(group -> groups.add(group.asString()));
            markers.add(new MarkerEntry(
                    entry.get("code").asString(),
                    entry.get("label").asString(),
                    entry.get("standardName").asString(),
                    groups,
                    entry.get("active").booleanValue()));
        }
        return List.copyOf(markers);
    }

    /** The release's membership set: one {@code MARKER|GROUP} pair per marker and eligible group. */
    static Set<String> pairs(List<MarkerEntry> markers) {
        Set<String> pairs = new LinkedHashSet<>();
        for (MarkerEntry marker : markers) {
            marker.eligibleGroups().forEach(group -> pairs.add(marker.code() + "|" + group));
        }
        return pairs;
    }
}
