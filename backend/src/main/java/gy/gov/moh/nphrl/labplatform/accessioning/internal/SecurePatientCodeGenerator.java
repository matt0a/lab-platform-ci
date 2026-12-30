package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * {@link PatientCodeGenerator} from {@link SecureRandom}: {@code P-} plus 6 characters drawn uniformly from the 31
 * characters the validator and the database CHECK accept (2-9 and A-Z without I, L and O), about 887 million codes.
 * The main app's check character (D40) comes later. A code is never logged.
 */
@Component
public class SecurePatientCodeGenerator implements PatientCodeGenerator {

    /** Exactly {@code [2-9A-HJKMNP-Z]} of {@link Patient#PATIENT_CODE}. */
    static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private static final int LENGTH = 6;

    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String next() {
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    /** The class of the random source, for the test that it is a cryptographically secure one. */
    static String sourceAlgorithmFamily() {
        return RANDOM.getClass().getName();
    }
}
