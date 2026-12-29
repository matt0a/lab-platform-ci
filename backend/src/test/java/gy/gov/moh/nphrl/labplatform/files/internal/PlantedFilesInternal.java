package gy.gov.moh.nphrl.labplatform.files.internal;

import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.InputStream;
import java.util.Optional;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.13): a type inside {@code files.internal}, public
 * only so that a planted violation in another package can depend on it, and an {@link ObjectStore} implementation in
 * the right package (the compliant case of the adapter rule). Never a bean (no stereotype annotation), never called.
 */
public final class PlantedFilesInternal implements ObjectStore {

    @Override
    public void put(ObjectKey key, InputStream content, long length, String contentType) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }

    @Override
    public Optional<StoredObject> get(ObjectKey key) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }

    @Override
    public boolean delete(ObjectKey key) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }

    @Override
    public boolean exists(ObjectKey key) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }
}
