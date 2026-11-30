package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;

/**
 * A problem carries a {@code traceId} only when the request really has one: no observation, no
 * tracing in it, or the empty span of a request that is not traced all mean no {@code traceId}, and
 * never an id of zeros.
 */
class TraceIdsTest {

  private static final String REAL_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Test
  void should_have_no_trace_id_when_the_request_has_no_observation() {
    MockServerWebExchange exchange = exchange();

    assertThat(TraceIds.of(exchange)).isEmpty();
  }

  @Test
  void should_have_no_trace_id_when_the_observation_has_no_tracing_in_it() {
    MockServerWebExchange exchange = exchange();
    observe(exchange);

    assertThat(TraceIds.of(exchange)).isEmpty();
  }

  @Test
  void should_have_no_trace_id_when_the_span_is_the_empty_one() {
    MockServerWebExchange exchange = exchange();
    trace(exchange, Span.NOOP);

    assertThat(TraceIds.of(exchange)).isEmpty();
  }

  @Test
  void should_have_no_trace_id_when_the_id_is_made_of_zeros() {
    MockServerWebExchange exchange = exchange();
    trace(exchange, spanWith("0".repeat(32)));

    assertThat(TraceIds.of(exchange)).isEmpty();
  }

  @Test
  void should_have_the_trace_id_of_the_span_when_the_request_is_traced() {
    MockServerWebExchange exchange = exchange();
    trace(exchange, spanWith(REAL_ID));

    assertThat(TraceIds.of(exchange)).contains(REAL_ID);
  }

  // ---- helpers ----

  private static MockServerWebExchange exchange() {
    return MockServerWebExchange.from(MockServerHttpRequest.get("/anything").build());
  }

  private static ServerRequestObservationContext observe(MockServerWebExchange exchange) {
    ServerRequestObservationContext observation =
        new ServerRequestObservationContext(
            exchange.getRequest(), (MockServerHttpResponse) exchange.getResponse(), Map.of());
    exchange
        .getAttributes()
        .put(ServerRequestObservationContext.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, observation);
    return observation;
  }

  private static void trace(MockServerWebExchange exchange, Span span) {
    TracingContext tracing = new TracingContext();
    tracing.setSpan(span);
    observe(exchange).put(TracingContext.class, tracing);
  }

  private static Span spanWith(String traceId) {
    TraceContext context = mock(TraceContext.class);
    when(context.traceId()).thenReturn(traceId);
    Span span = mock(Span.class);
    when(span.context()).thenReturn(context);
    return span;
  }
}
