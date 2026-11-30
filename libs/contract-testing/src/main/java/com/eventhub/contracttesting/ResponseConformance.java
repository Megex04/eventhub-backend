package com.eventhub.contracttesting;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checks one HTTP response against an OpenAPI contract, for stacks where there is no MockMvc
 * matcher (WebFlux). It looks at what the validator looks at: the status is declared for the
 * operation, the content type, the required headers (the {@code Retry-After} of a 429, for one) and
 * the body match the declared schema.
 *
 * <p>Opt-in: {@link #rejectingUndeclaredProperties()} also fails on a property in the JSON body
 * that the schema does not declare, which OpenAPI validators accept unless the schema says {@code
 * additionalProperties: false}. See {@link UndeclaredProperties} for what counts as free.
 *
 * <p>Immutable; the services that already use {@link OpenApiContracts} are not affected.
 */
public final class ResponseConformance {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final String name;
  private final OpenAPI spec;
  private final OpenApiInteractionValidator validator;
  private final UndeclaredProperties undeclared;
  private final boolean rejectUndeclared;

  private ResponseConformance(
      String name,
      OpenAPI spec,
      OpenApiInteractionValidator validator,
      UndeclaredProperties undeclared,
      boolean rejectUndeclared) {
    this.name = name;
    this.spec = spec;
    this.validator = validator;
    this.undeclared = undeclared;
    this.rejectUndeclared = rejectUndeclared;
  }

  /** A contract of {@code contracts/openapi}, such as {@code notification-api.yaml}. */
  public static ResponseConformance forContract(String fileName) {
    return forFile(fileName, OpenApiContracts.pathOf(fileName));
  }

  /** A specification outside {@code contracts/}: the tests of this library. */
  static ResponseConformance forSpec(Path spec) {
    return forFile(spec.getFileName().toString(), spec);
  }

  private static ResponseConformance forFile(String name, Path spec) {
    OpenAPI api = parse(spec);
    return new ResponseConformance(
        name, api, OpenApiContracts.validatorFor(spec, true), new UndeclaredProperties(api), false);
  }

  /** The same check, and it also fails on properties of a JSON body that the schema leaves out. */
  public ResponseConformance rejectingUndeclaredProperties() {
    return new ResponseConformance(name, spec, validator, undeclared, true);
  }

  /**
   * The default the contract declares for a parameter, as text, or {@code null} when it has none. A
   * test that compares what a service does with no parameter against this one is checking the
   * service against the contract, not against a constant copied from it.
   *
   * @param pathTemplate the path as the contract writes it, such as {@code /api/v1/notifications}
   */
  public String parameterDefault(String method, String pathTemplate, String parameter) {
    var item = spec.getPaths().get(pathTemplate);
    if (item == null) {
      throw new IllegalArgumentException("No path " + pathTemplate + " in " + name);
    }
    var operation =
        switch (method.toUpperCase(Locale.ROOT)) {
          case "GET" -> item.getGet();
          case "POST" -> item.getPost();
          case "PATCH" -> item.getPatch();
          case "PUT" -> item.getPut();
          case "DELETE" -> item.getDelete();
          default -> throw new IllegalArgumentException("Unsupported method " + method);
        };
    if (operation == null || operation.getParameters() == null) {
      throw new IllegalArgumentException("No parameters for " + method + " " + pathTemplate);
    }
    return operation.getParameters().stream()
        .filter(candidate -> parameter.equals(candidate.getName()))
        .findFirst()
        .map(found -> found.getSchema().getDefault())
        .map(String::valueOf)
        .orElse(null);
  }

  /**
   * Checks a JSON that is not a whole response (the data of a server-sent event) against a schema
   * of the contract, by name: required fields, types, formats and, when asked for, undeclared
   * properties.
   *
   * @throws IllegalArgumentException when the contract has no such schema
   * @throws AssertionError listing everything that does not conform
   */
  public void assertSchemaConforms(String schemaName, String json) {
    var schemas = spec.getComponents() == null ? null : spec.getComponents().getSchemas();
    if (schemas == null || !schemas.containsKey(schemaName)) {
      throw new IllegalArgumentException("No schema " + schemaName + " in " + name);
    }
    // The schema becomes the 200 of a made-up operation, so the check is the one a response gets.
    Schema<?> reference = new Schema<>().$ref("#/components/schemas/" + schemaName);
    ApiResponse ok =
        new ApiResponse()
            .description("the schema")
            .content(
                new Content().addMediaType("application/json", new MediaType().schema(reference)));
    OpenAPI derived =
        new OpenAPI()
            .openapi("3.0.3")
            .info(new Info().title("derived").version("1"))
            .components(spec.getComponents())
            .paths(
                new Paths()
                    .addPathItem(
                        "/schema",
                        new PathItem()
                            .get(
                                new Operation()
                                    .responses(new ApiResponses().addApiResponse("200", ok)))));
    new ResponseConformance(
            name + "#" + schemaName,
            derived,
            OpenApiContracts.validatorForInline(Json.pretty(derived), true),
            new UndeclaredProperties(derived),
            rejectUndeclared)
        .assertConforms(
            "GET", "/schema", 200, Map.of("Content-Type", List.of("application/json")), json);
  }

  /**
   * @param headers response headers by name (any case); {@code Content-Type} is read from here
   * @param body the body as text; may be empty
   * @throws AssertionError listing everything that does not conform
   */
  public void assertConforms(
      String method, String path, int status, Map<String, List<String>> headers, String body) {
    List<String> problems = new ArrayList<>(validate(method, path, status, headers, body));
    if (rejectUndeclared) {
      problems.addAll(undeclaredProperties(method, path, status, headers, body));
    }
    if (!problems.isEmpty()) {
      throw new AssertionError(
          "%s %s -> %d does not conform to %s:%n - %s"
              .formatted(method, path, status, name, String.join("\n - ", problems)));
    }
  }

  private List<String> validate(
      String method, String path, int status, Map<String, List<String>> headers, String body) {
    SimpleResponse.Builder response = SimpleResponse.Builder.status(status);
    headers.forEach((header, values) -> {
      if (header.equalsIgnoreCase("Content-Type")) {
        response.withContentType(values.getFirst());
      } else {
        response.withHeader(header, values);
      }
    });
    if (body != null && !body.isEmpty()) {
      response.withBody(body);
    }
    ValidationReport report =
        validator.validateResponse(
            path, Request.Method.valueOf(method.toUpperCase(Locale.ROOT)), response.build());
    return report.getMessages().stream()
        .filter(message -> message.getLevel() == ValidationReport.Level.ERROR)
        .map(ValidationReport.Message::getMessage)
        .toList();
  }

  private List<String> undeclaredProperties(
      String method, String path, int status, Map<String, List<String>> headers, String body) {
    String contentType = header(headers, "Content-Type");
    if (body == null || body.isBlank() || contentType == null || !contentType.contains("json")) {
      return List.of();
    }
    JsonNode tree = readTree(body);
    if (tree == null) {
      return List.of(); // not JSON: the validator has already said so
    }
    return undeclared.find(method, path, status, contentType, tree).stream()
        .map(property -> "property " + property + " is not declared by the schema")
        .toList();
  }

  private static String header(Map<String, List<String>> headers, String name) {
    return headers.entrySet().stream()
        .filter(entry -> entry.getKey().equalsIgnoreCase(name))
        .map(entry -> entry.getValue().getFirst())
        .findFirst()
        .orElse(null);
  }

  private static JsonNode readTree(String body) {
    try {
      return JSON.readTree(body);
    } catch (IOException e) {
      return null;
    }
  }

  private static OpenAPI parse(Path spec) {
    // Keep $ref and allOf as written: the walk follows them itself, so the schemas are never
    // rewritten.
    ParseOptions options = new ParseOptions();
    options.setResolve(false);
    options.setResolveFully(false);
    options.setResolveCombinators(false);
    OpenAPI openApi =
        new OpenAPIV3Parser().readLocation(spec.toUri().toString(), null, options).getOpenAPI();
    if (openApi == null) {
      throw new IllegalArgumentException("The contract " + spec + " could not be parsed");
    }
    return openApi;
  }
}
