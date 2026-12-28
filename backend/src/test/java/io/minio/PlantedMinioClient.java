package io.minio;

/**
 * Test-only stand-in for a provider SDK class (plan M2.14), in a package on {@code PortabilityArchitectureTest}'s
 * deny-list, so that the rule "no main class depends on a provider SDK" is proved to fail on a real deny-listed package
 * without any SDK on the class path. Not the MinIO SDK and not part of it: it holds nothing and is never called.
 */
public final class PlantedMinioClient {

    private PlantedMinioClient() {}

    public static String planted() {
        return "architecture fixture";
    }
}
