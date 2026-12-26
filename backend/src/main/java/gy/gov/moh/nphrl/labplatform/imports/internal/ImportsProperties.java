package gy.gov.moh.nphrl.labplatform.imports.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The settings of the file import (main-application plan 5c (i); step S5.10a). Later steps add the deadlines, the slots
 * and the limits (S5.10b, S5.10i, S5.10j).
 *
 * @param openOutsideSyntheticProfiles {@code labplatform.imports.open-outside-synthetic-profiles}: whether loading files
 *     is open outside the synthetic profiles ({@code true} or {@code false}, default {@code false}). Bound as text and
 *     read by {@link ImportGate}, so a value that is neither stops the start with a fixed message that does not repeat it
 *     (the binder's conversion error would). Set to {@code true} only by a reviewed change, once {@code docs/DEFERRED.md}
 *     items 54 (a) and (c) and 67 are closed and the Director has decided on the DPIA (D45); it never makes a load
 *     synthetic
 */
@ConfigurationProperties("labplatform.imports")
record ImportsProperties(@DefaultValue("false") String openOutsideSyntheticProfiles) {}
