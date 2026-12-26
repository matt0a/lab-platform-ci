package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Test-only access to the config module's own vocabulary parser ({@link IsolateVocabularyParser}), for unit tests in
 * other modules that need a form version's {@link Vocabulary} without Spring (the seed generator's test, S3b.13 U4a).
 * So those tests read the panels exactly as {@code IsolateVocabularies} serves them, never through a second parser.
 */
public final class TestIsolateVocabularies {

    private TestIsolateVocabularies() {}

    /** As {@code IsolateVocabularies} parses a stored version: {@code schema}'s repeatable group {@code isolatesField}. */
    public static Vocabulary parse(UUID formSchemaId, int version, JsonNode schema, String isolatesField) {
        return IsolateVocabularyParser.parse(formSchemaId, version, schema, isolatesField);
    }
}
