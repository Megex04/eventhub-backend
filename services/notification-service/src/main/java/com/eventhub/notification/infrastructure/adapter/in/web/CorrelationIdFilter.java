package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.infrastructure.config.MdcCorrelationIdProvider;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/**
 * Gives every request a correlation id: the one the caller sent in {@code X-Correlation-Id} when it
 * is a valid UUID, a fresh one otherwise. It goes back to the caller in the response header, and
 * into the Reactor Context, from where context propagation puts it in the MDC of whatever thread
 * runs the request's work. It runs before the security chain, so even a rejected request is
 * traceable. Only the header and the logs carry it: no response body does.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter implements WebFilter {

  static final String HEADER = "X-Correlation-Id";

  private final IdGenerator ids;

  CorrelationIdFilter(IdGenerator ids) {
    this.ids = ids;
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    UUID correlationId =
        fromHeader(exchange.getRequest().getHeaders().getFirst(HEADER)).orElseGet(ids::newId);
    exchange.getResponse().getHeaders().set(HEADER, correlationId.toString());
    return chain
        .filter(exchange)
        .contextWrite(Context.of(MdcCorrelationIdProvider.KEY, correlationId.toString()));
  }

  private static Optional<UUID> fromHeader(String value) {
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(value.strip()));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
