package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.CONTRACT;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Who may open the stream, and with what Last-Event-ID. A token is accepted up to a minute after
 * its {@code exp} by the default validator, like in catalog and booking; the stream is stricter,
 * because it lives until {@code exp}: a token that has already expired is a 401 here and nowhere
 * else.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Timeout(30)
class StreamAuthIT extends StreamIT {

  private final UUID user = UUID.randomUUID();

  @Autowired private WebTestClient client;

  // ---- the token ----

  @Test
  void should_answer_401_with_a_challenge_when_there_is_no_token() {
    try (SseClient sse = SseClient.open(port, null)) {
      assertUnauthorized(sse);
      assertThat(sse.headers().firstValue("WWW-Authenticate")).contains("Bearer");
    }
  }

  @Test
  void should_answer_401_when_the_token_expired_long_ago() {
    try (SseClient sse = SseClient.open(port, TestTokens.expired(user))) {
      assertUnauthorized(sse);
    }
  }

  @Test
  void should_answer_401_when_the_token_expired_a_second_ago_inside_the_default_tolerance() {
    try (SseClient sse = SseClient.open(port, TestTokens.forUser(user, Duration.ofSeconds(-1)))) {
      assertUnauthorized(sse);
      assertThat(sse.headers().firstValue("WWW-Authenticate"))
          .contains("Bearer error=\"invalid_token\"");
    }
  }

  @Test
  void should_answer_401_when_the_token_expires_exactly_now() {
    try (SseClient sse = SseClient.open(port, TestTokens.forUser(user, Duration.ZERO))) {
      assertUnauthorized(sse);
    }
  }

  @Test
  void should_open_the_stream_when_the_token_has_not_expired() {
    try (SseClient sse = SseClient.open(port, TestTokens.forUser(user, Duration.ofMinutes(1)))) {
      assertThat(sse.status()).isEqualTo(200);
    }
  }

  @Test
  void should_keep_the_default_tolerance_on_the_rest_of_the_api_when_the_token_just_expired() {
    client
        .get()
        .uri("/api/v1/notifications")
        .headers(h -> h.setBearerAuth(TestTokens.forUser(user, Duration.ofSeconds(-1))))
        .exchange()
        .expectStatus()
        .isOk();
  }

  // ---- Last-Event-ID ----

  @ParameterizedTest
  @ValueSource(strings = {"abc", "-1", "1.5", "0x1F", "1234567890123456789"})
  void should_answer_400_naming_the_header_and_not_its_value_when_last_event_id_is_invalid(
      String invalid) {
    try (SseClient sse =
        SseClient.open(
            port, TestTokens.forUser(user), java.util.Map.of("Last-Event-ID", invalid))) {
      String body = sse.body();

      assertThat(sse.status()).isEqualTo(400);
      CONTRACT.assertConforms("GET", STREAM, 400, sse.headers().map(), body);
      assertThat(body)
          .contains("\"type\":\"https://eventhub.dev/problems/validation-failed\"")
          .contains("\"field\":\"Last-Event-ID\"");
      assertThat(errorsOf(body)).doesNotContain(invalid);
    }
  }

  @Test
  void should_open_the_stream_when_last_event_id_has_the_most_digits_the_contract_allows() {
    try (SseClient sse = resume(user, 999_999_999_999_999_999L)) {
      assertThat(sse.status()).isEqualTo(200);
    }
  }

  // ---- helpers ----

  private static void assertUnauthorized(SseClient sse) {
    String body = sse.body();

    assertThat(sse.status()).isEqualTo(401);
    CONTRACT.assertConforms("GET", STREAM, 401, sse.headers().map(), body);
    assertThat(body).contains("\"type\":\"https://eventhub.dev/problems/unauthorized\"");
    assertThat(sse.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
  }

  /** The {@code errors} member, without the random trace id that follows it. */
  private static String errorsOf(String body) {
    return body.substring(body.indexOf("\"errors\""))
        .replaceAll(",?\"traceId\":\"[0-9a-f]{32}\"", "");
  }
}
