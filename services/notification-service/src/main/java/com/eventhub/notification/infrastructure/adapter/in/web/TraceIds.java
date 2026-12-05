package com.eventhub.notification.infrastructure.adapter.in.web;

import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import java.util.Optional;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.web.server.ServerWebExchange;

/**
 * The trace id of a request, as catalog and booking put it in their problem bodies.
 *
 * <p>It is read from the observation the framework opened for the request, which the exchange keeps
 * for its whole life. The MDC cannot be relied on for this: an error handler runs after the filter
 * chain has unwound, when the scope of the request is already closed. A request that is not traced
 * has no trace id at all (the contract makes it optional), never one made of zeros.
 */
final class TraceIds {

  private TraceIds() {}

  static Optional<String> of(ServerWebExchange exchange) {
    return ServerRequestObservationContext.findCurrent(exchange.getAttributes())
        .map(observation -> observation.<TracingContext>get(TracingContext.class))
        .map(TracingContext::getSpan)
        .map(span -> span.context().traceId())
        .filter(TraceIds::isReal);
  }

  /** The span of a request that is not traced has no id, or one made of zeros. */
  private static boolean isReal(String traceId) {
    return traceId != null && !traceId.isBlank() && !traceId.chars().allMatch(c -> c == '0');
  }
}
