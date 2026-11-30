package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.in.TooManyStreamsException;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.NotificationNotFoundException;
import com.eventhub.notification.infrastructure.adapter.in.web.ProblemWriter.FieldViolation;
import com.eventhub.notification.infrastructure.config.MdcCorrelationIdProvider;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.server.MethodNotAllowedException;
import org.springframework.web.server.NotAcceptableStatusException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

/**
 * Turns every failure into a problem+json, whichever layer raised it. It runs before WebFlux's
 * default error handler, so a route that does not exist, a method that is not allowed or a path
 * variable that is not a UUID answer in the same format as a domain error. What it says is fixed
 * per kind of failure: the message of an exception we did not write never reaches the client, and
 * an unexpected failure is logged here (with the correlation id of the request) and answered as a
 * plain 500.
 */
@Component
@Order(-2)
class ProblemExceptionHandler implements ErrorWebExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ProblemExceptionHandler.class);
  private static final String TRACE_ID_KEY = "traceId";

  private final ProblemWriter writer;
  private final StreamPolicy policy;

  ProblemExceptionHandler(ProblemWriter writer, StreamPolicy policy) {
    this.writer = writer;
    this.policy = policy;
  }

  @Override
  public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
    HttpHeaders headers = new HttpHeaders();
    ProblemDetail problem = toProblem(exchange, error, headers);
    return writer.write(exchange, problem, headers);
  }

  private ProblemDetail toProblem(
      ServerWebExchange exchange, Throwable error, HttpHeaders headers) {
    return switch (error) {
      case InvalidValueException e ->
          ProblemWriter.validation(
              List.of(new FieldViolation(e.field(), e.getMessage())), exchange);
      case NotificationNotFoundException e ->
          problem(
              exchange,
              HttpStatus.NOT_FOUND,
              "notification-not-found",
              "Notification not found",
              "The notification does not exist");
      case TooManyStreamsException e -> tooManyStreams(exchange, headers);
      case ConstraintViolationException e -> ProblemWriter.validation(violations(e), exchange);
      case HandlerMethodValidationException e -> constraintsBroken(exchange, e);
      case ServerWebInputException e -> badInput(exchange, e);
      case MethodNotAllowedException e -> methodNotAllowed(exchange, e, headers);
      case NotAcceptableStatusException e ->
          problem(
              exchange,
              HttpStatus.NOT_ACCEPTABLE,
              "not-acceptable",
              "Not acceptable",
              "The resource cannot be served in the requested format");
      case ResponseStatusException e -> byStatus(exchange, e.getStatusCode());
      default -> unexpected(exchange, error);
    };
  }

  /** A parameter breaks a constraint of the contract (a size over the maximum, a negative page). */
  private static ProblemDetail constraintsBroken(
      ServerWebExchange exchange, HandlerMethodValidationException error) {
    List<FieldViolation> violations =
        error.getParameterValidationResults().stream()
            .flatMap(result ->
                result.getResolvableErrors().stream()
                    .map(broken ->
                        new FieldViolation(
                            parameterName(result.getMethodParameter()),
                            broken.getDefaultMessage())))
            .toList();
    return ProblemWriter.validation(violations, exchange);
  }

  /**
   * A parameter that could not be read: not a number where a number is expected, not a UUID, or
   * missing. It says which parameter and never what was sent, as booking does.
   */
  private static ProblemDetail badInput(ServerWebExchange exchange, ServerWebInputException error) {
    MethodParameter parameter = error.getMethodParameter();
    if (parameter == null) {
      return problem(
          exchange,
          HttpStatus.BAD_REQUEST,
          "invalid-request",
          "Invalid request",
          "A parameter of the request is missing or malformed");
    }
    String message =
        error.getCause() != null
            ? "The value has an invalid format"
            : "The value is missing or invalid";
    return ProblemWriter.validation(
        List.of(new FieldViolation(parameterName(parameter), message)), exchange);
  }

  /**
   * The name the contract gives the parameter: the one in its annotation, else the declared one.
   */
  private static String parameterName(MethodParameter parameter) {
    RequestParam query = parameter.getParameterAnnotation(RequestParam.class);
    if (query != null && !query.value().isEmpty()) {
      return query.value();
    }
    PathVariable path = parameter.getParameterAnnotation(PathVariable.class);
    if (path != null && !path.value().isEmpty()) {
      return path.value();
    }
    RequestHeader header = parameter.getParameterAnnotation(RequestHeader.class);
    if (header != null && !header.value().isEmpty()) {
      return header.value();
    }
    return String.valueOf(parameter.getParameterName());
  }

  private ProblemDetail tooManyStreams(ServerWebExchange exchange, HttpHeaders headers) {
    headers.set(HttpHeaders.RETRY_AFTER, Long.toString(policy.retryAfterSeconds()));
    return problem(
        exchange,
        HttpStatus.TOO_MANY_REQUESTS,
        "too-many-streams",
        "Too many streams",
        "You already have the maximum number of streams open");
  }

  private ProblemDetail methodNotAllowed(
      ServerWebExchange exchange, MethodNotAllowedException error, HttpHeaders headers) {
    headers.setAllow(error.getSupportedMethods());
    return problem(
        exchange,
        HttpStatus.METHOD_NOT_ALLOWED,
        "method-not-allowed",
        "Method not allowed",
        "The method is not supported for this resource");
  }

  private ProblemDetail byStatus(ServerWebExchange exchange, HttpStatusCode status) {
    if (status.value() == 404) {
      return problem(
          exchange, HttpStatus.NOT_FOUND, "not-found", "Not found", "The resource does not exist");
    }
    if (status.is5xxServerError()) {
      return internalError(exchange);
    }
    return problem(
        exchange, status, "request-failed", "Request failed", "The request could not be processed");
  }

  /**
   * Logged with its stack for the operators; the client gets none of it. This runs after the filter
   * chain has unwound, so the request's context is no longer around: the correlation id is taken
   * from the response header the filter set at the start and the trace id from the request's
   * observation (the one the body carries), and both are put in the MDC for the line.
   */
  private ProblemDetail unexpected(ServerWebExchange exchange, Throwable error) {
    String correlationId = exchange.getResponse().getHeaders().getFirst(CorrelationIdFilter.HEADER);
    MDC.put(MdcCorrelationIdProvider.KEY, correlationId);
    TraceIds.of(exchange).ifPresent(traceId -> MDC.put(TRACE_ID_KEY, traceId));
    try {
      log.error(
          "Unhandled failure on {} {}",
          exchange.getRequest().getMethod(),
          exchange.getRequest().getPath().value(),
          error);
    } finally {
      MDC.remove(MdcCorrelationIdProvider.KEY);
      MDC.remove(TRACE_ID_KEY);
    }
    return internalError(exchange);
  }

  private static ProblemDetail internalError(ServerWebExchange exchange) {
    return problem(
        exchange,
        HttpStatus.INTERNAL_SERVER_ERROR,
        "internal-error",
        "Internal server error",
        "An unexpected error occurred");
  }

  private static List<FieldViolation> violations(ConstraintViolationException error) {
    Set<jakarta.validation.ConstraintViolation<?>> found = error.getConstraintViolations();
    return found.stream()
        .map(violation -> new FieldViolation(lastNode(violation), violation.getMessage()))
        .toList();
  }

  /** {@code streamNotifications.lastEventID} becomes {@code lastEventID}. */
  private static String lastNode(jakarta.validation.ConstraintViolation<?> violation) {
    String path = violation.getPropertyPath().toString();
    return path.substring(path.lastIndexOf('.') + 1);
  }

  private static ProblemDetail problem(
      ServerWebExchange exchange, HttpStatusCode status, String slug, String title, String detail) {
    return ProblemWriter.problem(status, slug, title, detail, exchange);
  }
}
