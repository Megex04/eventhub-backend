package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.eventhub.notification.support.LogCapture;
import com.eventhub.notification.support.ProbeController;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * The correlation id: accepted when valid, generated otherwise, returned in the header, and present
 * in the MDC of every log line of the request, whichever thread wrote it and also on failures.
 * BlockHound watches throughout (the context propagation must not block).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class CorrelationIdIT {

  private static final String HEADER = "X-Correlation-Id";
  private static final String MDC_KEY = "correlationId";
  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_echo_the_correlation_id_when_the_caller_sends_a_valid_one() {
    UUID sent = UUID.randomUUID();

    request("/probe/ok", sent.toString()).expectHeader().valueEquals(HEADER, sent.toString());
  }

  @Test
  void should_generate_a_new_one_for_each_request_when_the_caller_sends_none() {
    String first =
        request("/probe/ok", null).returnResult(String.class).getResponseHeaders().getFirst(HEADER);
    String second =
        request("/probe/ok", null).returnResult(String.class).getResponseHeaders().getFirst(HEADER);

    assertThat(UUID.fromString(first)).isNotEqualTo(UUID.fromString(second));
  }

  @Test
  void should_replace_the_header_with_a_generated_id_when_the_one_sent_is_not_a_uuid() {
    String answered =
        request("/probe/ok", "not-a-uuid")
            .returnResult(String.class)
            .getResponseHeaders()
            .getFirst(HEADER);

    assertThat(UUID.fromString(answered)).isNotNull();
    assertThat(answered).isNotEqualTo("not-a-uuid");
  }

  @Test
  void should_log_each_line_with_the_id_of_its_own_request_when_two_requests_follow_each_other() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    try (LogCapture log = LogCapture.of(ProbeController.LOGGER)) {
      request("/probe/log", first.toString()).expectStatus().isOk();
      List<ILoggingEvent> afterFirst = log.events();
      log.clear();
      request("/probe/log", second.toString()).expectStatus().isOk();
      List<ILoggingEvent> afterSecond = log.events();

      // Both lines of each request, the one after a hop to another thread included.
      assertThat(afterFirst).hasSize(2).allSatisfy(event -> assertMdc(event, first));
      assertThat(afterSecond).hasSize(2).allSatisfy(event -> assertMdc(event, second));
      assertThat(afterSecond)
          .noneSatisfy(event ->
              assertThat(event.getMDCPropertyMap().get(MDC_KEY)).isEqualTo(first.toString()));
    }
  }

  @Test
  void should_log_the_correlation_id_of_the_request_when_the_request_fails() {
    UUID id = UUID.randomUUID();
    try (LogCapture log = LogCapture.of(ProblemExceptionHandler.class)) {
      request("/probe/boom", id.toString()).expectStatus().is5xxServerError();

      assertThat(log.events()).isNotEmpty().allSatisfy(event -> assertMdc(event, id));
    }
  }

  @Test
  void should_not_leave_the_id_behind_on_the_thread_when_the_request_is_over() {
    UUID id = UUID.randomUUID();
    request("/probe/log", id.toString()).expectStatus().isOk();

    try (LogCapture log = LogCapture.of(ProbeController.LOGGER)) {
      org.slf4j.LoggerFactory.getLogger(ProbeController.LOGGER).info("outside-any-request");

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> assertThat(event.getMDCPropertyMap()).doesNotContainKey(MDC_KEY));
    }
  }

  // ---- helpers ----

  private WebTestClient.ResponseSpec request(String path, String correlationId) {
    return client
        .get()
        .uri(path)
        .headers(headers -> {
          headers.setBearerAuth(TestTokens.forUser(USER));
          if (correlationId != null) {
            headers.set(HEADER, correlationId);
          }
        })
        .exchange();
  }

  private static void assertMdc(ILoggingEvent event, UUID expected) {
    assertThat(event.getMDCPropertyMap()).containsEntry(MDC_KEY, expected.toString());
  }
}
