package com.eventhub.contracttesting;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds the properties of a JSON response that its schema does not declare.
 *
 * <p>OpenAPI validators accept an extra property unless the schema says {@code
 * additionalProperties: false}. This walks the body against the response schema of the operation
 * and reports every property nobody declared, as a path such as {@code $.content[0].surprise}.
 *
 * <ul>
 *   <li>{@code $ref} is followed, and {@code allOf} (also {@code oneOf} and {@code anyOf}, read as
 *       a union) contributes the properties of every part. The schemas are never rewritten.
 *   <li>A free object is left alone: one with no declared properties at all, and one that allows
 *       additional properties ({@code additionalProperties: true} or a schema).
 *   <li>Arrays are checked element by element.
 * </ul>
 */
final class UndeclaredProperties {

  private static final int MAX_DEPTH = 32;

  private final OpenAPI spec;

  UndeclaredProperties(OpenAPI spec) {
    this.spec = spec;
  }

  /** The paths of the undeclared properties in the body of this response, in document order. */
  List<String> find(String method, String path, int status, String contentType, JsonNode body) {
    return responseSchema(method, path, status, contentType)
        .map(schema -> {
          Set<String> found = new LinkedHashSet<>();
          check(schema, body, "$", found, 0);
          return List.copyOf(found);
        })
        .orElse(List.of());
  }

  // ---- the walk ----

  private void check(Schema<?> schema, JsonNode node, String at, Set<String> found, int depth) {
    if (depth > MAX_DEPTH) {
      return;
    }
    List<Schema<?>> parts = new ArrayList<>();
    flatten(schema, parts, 0);
    if (node.isObject()) {
      checkObject(parts, node, at, found, depth);
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        for (Schema<?> part : parts) {
          if (part.getItems() != null) {
            check(part.getItems(), node.get(i), at + "[" + i + "]", found, depth + 1);
          }
        }
      }
    }
  }

  private void checkObject(
      List<Schema<?>> parts, JsonNode node, String at, Set<String> found, int depth) {
    Map<String, List<Schema<?>>> declared = new LinkedHashMap<>();
    boolean open = false;
    for (Schema<?> part : parts) {
      if (part.getProperties() != null) {
        part.getProperties()
            .forEach(
                (name, sub) -> declared.computeIfAbsent(name, k -> new ArrayList<>()).add(sub));
      }
      open |= allowsAdditionalProperties(part);
    }
    if (declared.isEmpty()) {
      return; // a free object: nothing is declared, so nothing can be undeclared
    }
    for (var field : node.properties()) {
      List<Schema<?>> subs = declared.get(field.getKey());
      if (subs == null) {
        if (!open) {
          found.add(at + "." + field.getKey());
        }
        continue;
      }
      for (Schema<?> sub : subs) {
        check(sub, field.getValue(), at + "." + field.getKey(), found, depth + 1);
      }
    }
  }

  private static boolean allowsAdditionalProperties(Schema<?> schema) {
    Object additional = schema.getAdditionalProperties();
    return Boolean.TRUE.equals(additional) || additional instanceof Schema;
  }

  /** The schema itself and, followed through {@code $ref}, every part of allOf/oneOf/anyOf. */
  private void flatten(Schema<?> schema, List<Schema<?>> into, int depth) {
    if (schema == null || depth > MAX_DEPTH) {
      return;
    }
    Schema<?> resolved = resolve(schema);
    into.add(resolved);
    for (List<Schema> group :
        List.of(
            orEmpty(resolved.getAllOf()),
            orEmpty(resolved.getOneOf()),
            orEmpty(resolved.getAnyOf()))) {
      for (Schema<?> part : group) {
        flatten(part, into, depth + 1);
      }
    }
  }

  private static List<Schema> orEmpty(List<Schema> schemas) {
    return schemas == null ? List.of() : schemas;
  }

  private Schema<?> resolve(Schema<?> schema) {
    Schema<?> current = schema;
    for (int hops = 0; current.get$ref() != null && hops < MAX_DEPTH; hops++) {
      Schema<?> target = byRef(current.get$ref(), "#/components/schemas/");
      if (target == null) {
        throw new IllegalStateException("Unresolved schema reference " + current.get$ref());
      }
      current = target;
    }
    return current;
  }

  private Schema<?> byRef(String ref, String prefix) {
    if (!ref.startsWith(prefix) || spec.getComponents() == null) {
      return null;
    }
    Map<String, Schema> schemas = spec.getComponents().getSchemas();
    return schemas == null ? null : schemas.get(ref.substring(prefix.length()));
  }

  // ---- finding the response schema of the operation ----

  private Optional<Schema<?>> responseSchema(
      String method, String path, int status, String contentType) {
    return pathItem(path)
        .map(item -> operation(item, method))
        .map(Operation::getResponses)
        .map(responses ->
            responses.containsKey(String.valueOf(status))
                ? responses.get(String.valueOf(status))
                : responses.get("default"))
        .map(this::resolveResponse)
        .map(ApiResponse::getContent)
        .map(content -> mediaType(content, contentType))
        .map(MediaType::getSchema)
        .map(schema -> (Schema<?>) schema);
  }

  private Optional<PathItem> pathItem(String path) {
    if (spec.getPaths() == null) {
      return Optional.empty();
    }
    PathItem exact = spec.getPaths().get(path);
    if (exact != null) {
      return Optional.of(exact);
    }
    return spec.getPaths().entrySet().stream()
        .filter(entry -> template(entry.getKey()).matcher(path).matches())
        .map(Map.Entry::getValue)
        .findFirst();
  }

  private static Pattern template(String specPath) {
    StringBuilder regex = new StringBuilder();
    for (String part : specPath.split("(?=\\{)|(?<=\\})")) {
      regex.append(part.startsWith("{") ? "[^/]+" : Pattern.quote(part));
    }
    return Pattern.compile(regex.toString());
  }

  private static Operation operation(PathItem item, String method) {
    return switch (method.toUpperCase(Locale.ROOT)) {
      case "GET" -> item.getGet();
      case "POST" -> item.getPost();
      case "PUT" -> item.getPut();
      case "PATCH" -> item.getPatch();
      case "DELETE" -> item.getDelete();
      case "HEAD" -> item.getHead();
      case "OPTIONS" -> item.getOptions();
      default -> null;
    };
  }

  private ApiResponse resolveResponse(ApiResponse response) {
    String ref = response.get$ref();
    if (ref == null) {
      return response;
    }
    String prefix = "#/components/responses/";
    if (!ref.startsWith(prefix) || spec.getComponents() == null) {
      return null;
    }
    Map<String, ApiResponse> responses = spec.getComponents().getResponses();
    return responses == null ? null : responses.get(ref.substring(prefix.length()));
  }

  private static MediaType mediaType(Content content, String contentType) {
    if (contentType == null) {
      return null;
    }
    String bare = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    return content.get(bare);
  }
}
