package gy.gov.moh.nphrl.labplatform.shared.logging;

/**
 * The development marker (plan M2.6f, Amendment 14, D191): its presence on the class path, seen by
 * {@link LibraryLevelFloor} and {@link RedactingAppender} through their own class loader, is what lets the test
 * resources' {@code logback-dev-debug.xml} lift the library level floor. It lives in the TEST sources on purpose, so
 * the packaged application never holds it ({@code PackagedApplicationHasNoDebugLiftIT}). Its name is
 * {@link DevDebugLift#MARKER_CLASS}; it holds nothing and is never instantiated.
 */
public final class DevDebugMarker {

    private DevDebugMarker() {}
}
