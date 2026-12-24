package gy.gov.moh.nphrl.labplatform.privacyplantedround3.statics;

import java.util.List;

/**
 * Planted generic public type of a listed top-level package (the fresh reading before round 3, suggestion 7): as a root
 * by itself it is bound raw and reported unresolved, unless reviewed as a whole with {@code generic: <type>}.
 */
public record Page<T>(List<T> items) {}
