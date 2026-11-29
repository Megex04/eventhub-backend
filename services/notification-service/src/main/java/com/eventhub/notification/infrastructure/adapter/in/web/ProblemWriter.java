package com.eventhub.notification.infrastructure.adapter.in.web;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.result.view.ViewResolver;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The one place that renders an RFC 9457 problem ({@code application/problem+json}). Errors that
 * come out of a controller, out of the security chain or out of the framework itself all end here,
 * so they all look the same. Every problem carries the {@code traceId} of its request, like those
 * of catalog and booking; the correlation id travels only in the {@code X-Correlation-Id} header.
 * Never carries a stack trace, a message of an exception that was not ours, or a payload.
 */
@Component
public class ProblemWriter {

  static final String TYPE_BASE = "https://eventhub.dev/problems/";

  /** One entry of the {@code errors} member of a validation problem. */
  public record FieldViolation(String field, String message) {}

  private final ServerCodecConfigurer codecs;

  ProblemWriter(ServerCodecConfigurer codecs) {
    this.codecs = codecs;
  }

  public static ProblemDetail problem(
      HttpStatusCode status, String slug, String title, String detail, ServerWebExchange exchange) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(URI.create(TYPE_BASE + slug));
    problem.setTitle(title);
    problem.setInstance(URI.create(exchange.getRequest().getPath().value()));
    return problem;
  }

  public static ProblemDetail validation(
      List<FieldViolation> violations, ServerWebExchange exchange) {
    ProblemDetail problem =
        problem(
            HttpStatusCode.valueOf(400),
            "validation-failed",
            "Validation failed",
            "The request is not valid",
            exchange);
    problem.setProperty("errors", violations);
    return problem;
  }

  public Mono<Void> write(
      ServerWebExchange exchange, ProblemDetail problem, HttpHeaders extraHeaders) {
    if (exchange.getResponse().isCommitted()) {
      // Too late to say anything else: the connection is closed by whoever called us.
      return Mono.empty();
    }
    TraceIds.of(exchange).ifPresent(traceId -> problem.setProperty("traceId", traceId));
    return ServerResponse.status(problem.getStatus())
        .headers(headers -> headers.putAll(extraHeaders))
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .bodyValue(problem)
        .flatMap(response -> response.writeTo(exchange, context()));
  }

  private ServerResponse.Context context() {
    return new ServerResponse.Context() {
      @Override
      public List<HttpMessageWriter<?>> messageWriters() {
        return codecs.getWriters();
      }

      @Override
      public List<ViewResolver> viewResolvers() {
        return List.of();
      }
    };
  }
}
