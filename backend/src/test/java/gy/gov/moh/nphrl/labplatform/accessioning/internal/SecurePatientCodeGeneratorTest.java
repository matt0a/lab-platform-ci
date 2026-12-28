package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Generated patient codes (plan S1.13b, D40 demo version): the existing {@code P-XXXXXX} format, the exact alphabet
 * the validator and the database CHECK accept, from a cryptographically secure source.
 */
class SecurePatientCodeGeneratorTest {

    private final SecurePatientCodeGenerator generator = new SecurePatientCodeGenerator();

    @Test
    void theAlphabetIsExactlyTheValidatorsCharacterClass() {
        Set<Character> accepted = new HashSet<>();
        for (char c = '0'; c <= 'Z'; c++) {
            if (Patient.PATIENT_CODE.matcher("P-" + String.valueOf(c).repeat(6)).matches()) {
                accepted.add(c);
            }
        }
        Set<Character> alphabet = new HashSet<>();
        SecurePatientCodeGenerator.ALPHABET.chars().forEach(c -> alphabet.add((char) c));

        assertThat(alphabet).isEqualTo(accepted).hasSize(31).doesNotContain('0', 'O', '1', 'I', 'L');
        assertThat(SecurePatientCodeGenerator.ALPHABET).as("no duplicates").hasSize(alphabet.size());
    }

    @Test
    void everyGeneratedCodeIsValidAndTheyVary() {
        Set<String> codes = new HashSet<>();
        Set<Character> used = new HashSet<>();
        for (int i = 0; i < 20_000; i++) {
            String code = generator.next();
            assertThat(code).matches(Patient.PATIENT_CODE);
            codes.add(code);
            code.substring(2).chars().forEach(c -> used.add((char) c));
        }
        // 20,000 draws from 31^6 (about 887 million) codes: a repeat is possible but rare; many would mean a bad
        // source.
        assertThat(codes).hasSizeGreaterThan(19_990);
        assertThat(used).as("every character of the alphabet appears").hasSize(31);
    }

    @Test
    void theSourceIsSecureRandom() {
        assertThat(SecurePatientCodeGenerator.sourceAlgorithmFamily()).isEqualTo("java.security.SecureRandom");
    }
}
