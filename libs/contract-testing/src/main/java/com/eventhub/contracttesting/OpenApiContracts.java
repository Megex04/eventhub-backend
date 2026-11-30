package com.eventhub.contracttesting;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.report.LevelResolver;
import com.atlassian.oai.validator.report.ValidationReport.Level;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Builds the OpenAPI conformance validator for a contract in {@code contracts/openapi}, read in
 * place and never copied into a module.
 *
 * <p>The error cases of a test send deliberately malformed requests, so the validator judges
 * responses only: request body, parameter and security findings are ignored, while an unknown path
 * or method is still an error.
 */
public final class OpenApiContracts {

  private static final Path DIRECTORY =
      Path.of("../../contracts/openapi").toAbsolutePath().normalize();

  private OpenApiContracts() {}

  public static OpenApiInteractionValidator validatorFor(String fileName) {
    return validatorFor(pathOf(fileName), false);
  }

  /** The file of a contract in {@code contracts/openapi}; it must exist. */
  static Path pathOf(String fileName) {
    Path spec = DIRECTORY.resolve(fileName);
    if (!Files.isRegularFile(spec)) {
      throw new IllegalArgumentException("No OpenAPI contract " + fileName + " in " + DIRECTORY);
    }
    return spec;
  }

  /**
   * The validator for a specification file.
   *
   * <p>By default the validator itself rejects any property a schema does not declare, which is
   * what the services that call {@link #validatorFor(String)} rely on. That strictness reads {@code
   * allOf} parts one by one and so rejects valid responses, and it cannot leave a free object
   * alone; {@link ResponseConformance} switches it off ({@code ignoreUndeclaredProperties}) and
   * does the check itself, as an opt-in, in {@link UndeclaredProperties}.
   */
  static OpenApiInteractionValidator validatorFor(Path spec, boolean ignoreUndeclaredProperties) {
    return OpenApiInteractionValidator.createFor(spec.toUri().toString())
        .withLevelResolver(levels(ignoreUndeclaredProperties))
        .build();
  }

  /** The same, for a specification given as text (JSON or YAML). */
  static OpenApiInteractionValidator validatorForInline(
      String spec, boolean ignoreUndeclaredProperties) {
    return OpenApiInteractionValidator.createForInlineApiSpecification(spec)
        .withLevelResolver(levels(ignoreUndeclaredProperties))
        .build();
  }

  private static LevelResolver levels(boolean ignoreUndeclaredProperties) {
    LevelResolver.Builder levels =
        LevelResolver.create()
            .withLevel("validation.request.body", Level.IGNORE)
            .withLevel("validation.request.parameter", Level.IGNORE)
            .withLevel("validation.request.security", Level.IGNORE);
    if (ignoreUndeclaredProperties) {
      levels
          .withLevel("validation.schema.unevaluatedProperties", Level.IGNORE)
          .withLevel("validation.schema.additionalProperties", Level.IGNORE);
    }
    return levels.build();
  }
}
