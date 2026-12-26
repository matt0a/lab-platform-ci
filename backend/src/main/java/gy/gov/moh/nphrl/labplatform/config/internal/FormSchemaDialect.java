package gy.gov.moh.nphrl.labplatform.config.internal;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.AnnotationKeyword;
import com.networknt.schema.keyword.DisallowUnknownKeywordFactory;
import com.networknt.schema.path.PathType;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The strict JSON Schema dialect every form schema is compiled with (plan §2.7, review stage1-s1.7c): draft
 * 2020-12 plus the agreed {@code x-*} annotation keywords; any other unknown keyword fails, as in the frontend's
 * Ajv 2020 strict mode. Error locations are JSON Pointers. Same set-up as {@code ConfigContentTest.strictRegistry()}
 * (a test pins that the vocabularies are equal).
 */
public final class FormSchemaDialect {

    /** Draft 2020-12 meta-schema URI; every form schema declares it in {@code $schema}. */
    public static final String DRAFT_2020_12 = "https://json-schema.org/draft/2020-12/schema";

    /**
     * The only {@code x-*} annotation keywords a form schema may use (= the frontend Ajv vocabulary). S3b.4 added the
     * repeatable-group hints: {@code x-item-label} (the label of one entry, numbered by the form), {@code x-enum-groups}
     * (each code of a string enum to its group, e.g. organism to organism group) and {@code x-eligible-groups} (each
     * value of an array of enum to the groups it applies to, e.g. phenotype to organism groups). S3b.13 added the
     * panel hints of a culture isolate's susceptibility results: {@code x-panels} (each organism group's antibiotics,
     * with its caption as runs of text), {@code x-panel-exclusions} (antibiotics not reported for an organism),
     * {@code x-urine-only} (antibiotics recorded for urine isolates only), {@code x-breakpoints} (the breakpoint
     * edition) and {@code x-illustrative-panel} (the note while the panel is invented).
     */
    public static final Set<String> X_VOCABULARY = Set.of(
            "x-unit",
            "x-decimals",
            "x-reference-range",
            "x-critical-range",
            "x-enum-labels",
            "x-illustrative",
            "x-item-label",
            "x-enum-groups",
            "x-eligible-groups",
            "x-panels",
            "x-panel-exclusions",
            "x-urine-only",
            "x-breakpoints",
            "x-illustrative-panel");

    /**
     * The official draft 2020-12 meta-schema, loaded from the copy bundled in the networknt jar
     * ({@code draft/2020-12/...}); remote fetching is switched off, so it can never come from the network.
     * Compiled once; networknt schemas are safe to share between threads.
     */
    private static final Schema META_SCHEMA = SchemaRegistry.withDefaultDialect(
                    SpecificationVersion.DRAFT_2020_12,
                    builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources(false))
                            .schemaRegistryConfig(SchemaRegistryConfig.builder()
                                    .pathType(PathType.JSON_POINTER)
                                    .build()))
            .getSchema(SchemaLocation.of(DRAFT_2020_12));

    private FormSchemaDialect() {}

    /**
     * Validates {@code schema} as a document against the draft 2020-12 meta-schema (e.g. {@code "title": 7},
     * {@code "maxLength": 1.5} or {@code "multipleOf": 0} fail).
     *
     * @return each problem as {@code "<meta-schema keyword> at <pointer into the schema>"}, sorted; empty if valid
     */
    public static List<String> metaSchemaViolations(JsonNode schema) {
        return META_SCHEMA.validate(schema).stream()
                .map(error -> error.getKeyword() + " at " + error.getInstanceLocation())
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * A new registry with the strict dialect. A new one per schema: the registry remembers schemas by {@code $id},
     * and two files must never be confused.
     */
    public static SchemaRegistry registry() {
        Dialect dialect = Dialect.builder(Dialects.getDraft202012())
                .keywords(X_VOCABULARY.stream().map(AnnotationKeyword::new).toList())
                .unknownKeywordFactory(DisallowUnknownKeywordFactory.getInstance())
                .build();
        return SchemaRegistry.withDialect(
                dialect,
                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                        .pathType(PathType.JSON_POINTER)
                        .build()));
    }

    /**
     * Compiles {@code schema} with the strict dialect and initialises every validator, so an unknown keyword
     * anywhere in it fails here and not at the first validation.
     *
     * @throws RuntimeException from the validator library if the schema is not valid in the dialect
     */
    public static Schema compile(JsonNode schema) {
        Schema compiled = registry().getSchema(schema);
        compiled.initializeValidators();
        return compiled;
    }
}
