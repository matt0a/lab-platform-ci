package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.accessioning.internal.PatientCodeGenerator;
import gy.gov.moh.nphrl.labplatform.accessioning.internal.SecurePatientCodeGenerator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Test-only patient code source (plan S1.13b, D40): hands out scripted codes first (to force collisions with existing
 * patients), then falls back to the real secure generator. Registered as the primary {@link PatientCodeGenerator} by
 * {@link CreateHooks}, so every {@link DepartmentIsolationIT} subclass shares one context; unscripted it behaves
 * exactly like production.
 */
public class ScriptedPatientCodes implements PatientCodeGenerator {

    private final SecurePatientCodeGenerator real = new SecurePatientCodeGenerator();
    private final Queue<String> scripted = new ConcurrentLinkedQueue<>();

    /** The next generated codes, in this order; afterwards the real generator again. */
    public void script(List<String> codes) {
        scripted.addAll(codes);
    }

    /** Forgets scripted codes that were not used. */
    public void clear() {
        scripted.clear();
    }

    /** Scripted codes not used yet. */
    public int remaining() {
        return scripted.size();
    }

    @Override
    public String next() {
        String code = scripted.poll();
        return code != null ? code : real.next();
    }
}
