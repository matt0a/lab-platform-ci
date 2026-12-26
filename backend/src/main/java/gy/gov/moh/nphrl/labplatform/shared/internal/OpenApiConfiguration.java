package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI description served by springdoc at {@code /v3/api-docs} (plan step S1.11). It is the source of the
 * frontend's typed client, so everything here must be stable: fixed info, a fixed relative server, explicit
 * component names from {@link ApiDocs}.
 *
 * <p>Whether the description is served at all is decided by configuration: {@code springdoc.api-docs.enabled} and
 * {@code springdoc.swagger-ui.enabled} are false in {@code application.yaml} and true only in the dev profile
 * (the test profile enables the description, not Swagger UI). Access is decided by {@code SecurityConfiguration}
 * in {@code identity}: public in the dev profile only, otherwise a bearer token is required.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    static final String TITLE = "NPHRL Lab Data Platform API";

    /** Version of the API contract ({@code /api/v1}), not of the build, so the description does not churn. */
    static final String VERSION = "v1";

    static final String DESCRIPTION = """
            API of the NPHRL Lab Data Platform MVP (National Public Health Reference Laboratory, Ministry of \
            Health, Guyana).

            **All data served by this MVP is synthetic.** It contains no real patient data.

            Sign in with `POST /api/v1/auth/login` and send the returned token as \
            `Authorization: Bearer <token>` on every other request. Errors are RFC 9457 Problem Details \
            (`application/problem+json`); 400 responses list the invalid fields in `errors: [{field, message}]`.""";

    static final String UNAUTHORIZED_DESCRIPTION = "Missing, invalid or expired access token";

    @Bean
    OpenAPI labPlatformOpenApi() {
        return new OpenAPI()
                .info(new Info().title(TITLE).version(VERSION).description(DESCRIPTION))
                // Relative, so the description is the same on every host and port (the Vite dev server proxies
                // /api to the backend); springdoc would otherwise put the requesting host in here.
                .servers(List.of(new Server().url("/").description("Same origin as the web application")))
                .components(new Components()
                        .addSecuritySchemes(
                                ApiDocs.BEARER_AUTH,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("Access token from POST /api/v1/auth/login."))
                        // Main-application plan M3.11b, Errata G2: the session cookie, on the session's own operations.
                        .addSecuritySchemes(
                                ApiDocs.SESSION_COOKIE,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.COOKIE)
                                        .name(ApiDocs.SESSION_COOKIE_NAME)
                                        .description("The session cookie a sign-in sets (HttpOnly; the browser sends"
                                                + " it)."))
                        .addSchemas(ApiDocs.PROBLEM_SCHEMA, problemSchema())
                        .addSchemas(ApiDocs.PROBLEM_FIELD_ERROR_SCHEMA, fieldErrorSchema())
                        .addSchemas(ApiDocs.VALIDATION_PROBLEM_SCHEMA, validationProblemSchema()))
                // Every operation needs a token unless it opts out with an empty @SecurityRequirements.
                .addSecurityItem(new SecurityRequirement().addList(ApiDocs.BEARER_AUTH));
    }

    /** Adds the shared 401 Problem Details response to every operation that needs a token and lacks one. */
    @Bean
    GlobalOpenApiCustomizer unauthorizedResponseCustomizer() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            boolean securedByDefault =
                    openApi.getSecurity() != null && !openApi.getSecurity().isEmpty();
            openApi.getPaths()
                    .values()
                    .forEach(path -> path.readOperations().forEach(operation -> {
                        if (needsToken(operation, securedByDefault)) {
                            ApiResponses responses = operation.getResponses();
                            if (responses == null) {
                                responses = new ApiResponses();
                                operation.setResponses(responses);
                            }
                            if (!responses.containsKey("401")) {
                                responses.addApiResponse("401", problemResponse(UNAUTHORIZED_DESCRIPTION));
                            }
                        }
                    }));
        };
    }

    /**
     * Nullable object properties of component schemas (Codex S1.13b backend round 1): swagger-core writes a property
     * declared {@code types = {"object", "null"}} on a record type as {@code $ref} plus {@code type: [object, null]}.
     * The referenced schema still rejects {@code null}, and openapi-typescript then generates a non-nullable type. Such
     * a property becomes {@code anyOf: [{$ref}, {type: "null"}]} (OpenAPI 3.1 / JSON Schema 2020-12), keeping its
     * description.
     */
    @Bean
    GlobalOpenApiCustomizer nullableReferenceCustomizer() {
        return openApi -> {
            if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
                return;
            }
            openApi.getComponents().getSchemas().values().forEach(schema -> {
                Map<String, Schema> properties = schema.getProperties();
                if (properties == null) {
                    return;
                }
                properties.replaceAll((name, property) -> isNullableReference(property)
                        ? new Schema<Object>()
                                .description(property.getDescription())
                                .anyOf(List.of(
                                        new Schema<Object>().$ref(property.get$ref()),
                                        new Schema<Object>().types(Set.of("null"))))
                        : property);
            });
        };
    }

    /**
     * Boolean parameters with allowed values (Codex S1.13b backend round 1): {@code @Schema(allowableValues)} takes
     * strings, so swagger-core writes {@code type: boolean} with {@code enum: ["true"]}, which no value can satisfy.
     * The enum values of boolean parameter schemas are written as booleans ({@code enum: [true]}).
     */
    @Bean
    GlobalOpenApiCustomizer booleanEnumCustomizer() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            openApi.getPaths()
                    .values()
                    .forEach(path -> path.readOperations().forEach(operation -> {
                        if (operation.getParameters() != null) {
                            operation.getParameters().forEach(parameter -> booleanEnum(parameter.getSchema()));
                        }
                    }));
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void booleanEnum(Schema schema) {
        if (schema == null || schema.getEnum() == null) {
            return;
        }
        boolean isBoolean = "boolean".equals(schema.getType())
                || (schema.getTypes() != null && schema.getTypes().contains("boolean"));
        if (!isBoolean) {
            return;
        }
        List<Object> values = new java.util.ArrayList<>();
        for (Object value : schema.getEnum()) {
            values.add(value instanceof String text ? Boolean.valueOf(text) : value);
        }
        schema.setEnum(values);
    }

    private static boolean isNullableReference(Schema<?> property) {
        return property.get$ref() != null
                && property.getTypes() != null
                && property.getTypes().contains("null");
    }

    private static boolean needsToken(Operation operation, boolean securedByDefault) {
        return operation.getSecurity() == null
                ? securedByDefault
                : !operation.getSecurity().isEmpty();
    }

    private static ApiResponse problemResponse(String description) {
        return new ApiResponse()
                .description(description)
                .content(new Content()
                        .addMediaType(
                                ApiDocs.PROBLEM_JSON, new MediaType().schema(new Schema<>().$ref(ApiDocs.PROBLEM))));
    }

    /**
     * RFC 9457 members as Spring writes them; extension members are allowed. {@code type} is optional: Spring
     * omits it when it is {@code about:blank}, which is also what an absent {@code type} means (RFC 9457 §3.1.1).
     */
    private static Schema<Object> problemSchema() {
        return typed("object")
                .description("RFC 9457 Problem Details. Messages are fixed texts and never echo submitted values.")
                .addProperty(
                        "type",
                        typed("string")
                                .format("uri-reference")
                                // No `default`: openapi-typescript makes defaulted properties required,
                                // but Spring omits `type` when it is about:blank, so it must stay optional.
                                .description("Problem type URI. Absent means about:blank (RFC 9457 §3.1.1): the"
                                        + " HTTP status says it all"))
                .addProperty("title", typed("string").description("Short summary of the problem type"))
                .addProperty("status", typed("integer").format("int32").description("HTTP status code"))
                .addProperty("detail", typed("string").description("Explanation for this occurrence"))
                .addProperty(
                        "instance",
                        typed("string")
                                .format("uri-reference")
                                .description(
                                        "A fixed reference, never the request path (which can contain an identifier)"))
                .required(List.of("title", "status"))
                .additionalProperties(true);
    }

    private static Schema<Object> fieldErrorSchema() {
        return typed("object")
                .description("One invalid input field. The message never contains the submitted value.")
                .addProperty("field", typed("string").description("Name of the request field, e.g. username"))
                .addProperty("message", typed("string").description("What is wrong, in plain language"))
                .required(List.of("field", "message"));
    }

    private static Schema<Object> validationProblemSchema() {
        Schema<Object> errors = typed("array")
                .items(new Schema<>().$ref("#/components/schemas/" + ApiDocs.PROBLEM_FIELD_ERROR_SCHEMA))
                .description("Invalid fields; empty when the body could not be read at all");
        return new Schema<>()
                .description("400 Problem Details with the field errors to show next to the inputs.")
                .allOf(List.of(
                        new Schema<>().$ref(ApiDocs.PROBLEM),
                        typed("object").properties(Map.of("errors", errors)).required(List.of("errors"))));
    }

    /**
     * A schema with its type set for both OpenAPI 3.0 ({@code type}) and 3.1 ({@code types}) serialisation, so the
     * output does not depend on which spec version springdoc writes.
     */
    private static Schema<Object> typed(String type) {
        Schema<Object> schema = new Schema<>();
        schema.setType(type);
        schema.setTypes(Set.of(type));
        return schema;
    }
}
