/**
 * The privacy threshold (plan stage 4, design choices (e) and (f); decisions D140, D239, D240, D244, D246): the one
 * component that decides which figures are shown and which are hidden.
 *
 * <ul>
 *   <li><b>The engine.</b> {@link gy.gov.moh.nphrl.labplatform.privacy.SmallCounts} takes raw values, the department's
 *       effective threshold {@code k} and the {@link gy.gov.moh.nphrl.labplatform.privacy.Audience}, and returns shown
 *       values. It is pure: no database, no request scope. A count from 1 to {@code k - 1} is hidden (R1), a zero is
 *       shown (R2), a rate is hidden only with its own numerator or its denominator (R5, D246), a value derived from
 *       {@code n} values is hidden with {@code n}, and a comparison of two periods with either side (R6). Each value is
 *       decided on its own: nothing is hidden to protect another value (R4, D244).
 *   <li><b>Two audiences (R0, D240).</b> A record reader (who holds {@code RESULT_READ} in the department) sees exact
 *       values; a figures-only reader, and every file that leaves the department
 *       ({@link gy.gov.moh.nphrl.labplatform.privacy.Audience#leavingDepartment()}), sees small counts hidden. The setting
 *       {@code labplatform.privacy.hide-for-record-readers} hides them for record readers too. Resolving the audience
 *       from the access scope is not this module's: it depends on nothing but {@code shared}.
 *   <li><b>The shown types.</b> {@link gy.gov.moh.nphrl.labplatform.privacy.ShownCount},
 *       {@link gy.gov.moh.nphrl.labplatform.privacy.ShownRate},
 *       {@link gy.gov.moh.nphrl.labplatform.privacy.ShownMeasure} and
 *       {@link gy.gov.moh.nphrl.labplatform.privacy.ShownChange}: final classes whose constructors are package-private,
 *       so only {@code SmallCounts} makes them ({@code PrivacyArchitectureTest}). Their queries answer a
 *       {@code boolean} or an enum, never a number, and give one answer for every hidden raw value; their
 *       {@code toString()}, {@code equals} and {@code hashCode} use the shown form only. No class outside this module
 *       reads their numbers; it formats them through {@code ShownText} or, if it is on the reviewed list, plots them
 *       through {@code PlotValues} (plan M4.8b, M4.8a).
 *   <li><b>Settings.</b> {@link gy.gov.moh.nphrl.labplatform.privacy.PrivacyProperties}:
 *       {@code labplatform.privacy.minimum-count} (5 to 50) and {@code labplatform.privacy.hide-for-record-readers}.
 *       A department's configuration may raise its own threshold ({@code privacy.minimumCount}, checked by the
 *       {@code config} module when the files are loaded).
 * </ul>
 *
 * <p>The module depends on {@code shared} only.
 */
@ApplicationModule(
        displayName = "Privacy threshold",
        allowedDependencies = {"shared"})
package gy.gov.moh.nphrl.labplatform.privacy;

import org.springframework.modulith.ApplicationModule;
