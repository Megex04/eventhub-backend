package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.LogCapture;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec;

/**
 * Every failure, from a controller, from the framework or from nowhere in particular, is the same
 * RFC 9457 problem+json, with a type of its own and nothing that was not meant for the client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class ProblemHandlerIT {

  private static final String TYPE = "https://eventhub.dev/problems/";

  /** A W3C trace id: 32 lowercase hex digits, not the all-zero id of an empty span. */
  static final String TRACE_ID = "(?!0{32})[0-9a-f]{32}";

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_answer_404_with_its_own_type_when_the_route_does_not_exist() {
    problem(get("/api/v1/nothing-here"), 404, "not-found")
        .jsonPath("$.instance")
        .isEqualTo("/api/v1/nothing-here");
  }

  @Test
  void should_answer_404_when_the_notification_does_not_exist_without_naming_anything_else() {
    problem(get("/probe/missing"), 404, "notification-not-found")
        .jsonPath("$.detail")
        .isEqualTo("The notification does not exist");
  }

  @Test
  void should_answer_400_naming_the_field_when_a_value_is_invalid() {
    problem(get("/probe/invalid"), 400, "validation-failed")
        .jsonPath("$.errors[0].field")
        .isEqualTo("page")
        .jsonPath("$.errors[0].message")
        .isEqualTo("page must not be negative");
  }

  @Test
  void
      should_answer_400_naming_the_variable_and_not_its_value_when_a_path_variable_is_not_a_uuid() {
    problem(get("/probe/uuid/not-a-uuid"), 400, "validation-failed")
        .jsonPath("$.errors[0].field")
        .isEqualTo("id")
        .jsonPath("$.errors[0].message")
        .value(String.class, message -> assertThat(message).doesNotContain("not-a-uuid"));
  }

  @Test
  void should_answer_405_with_the_allowed_methods_when_the_method_is_not_supported() {
    ResponseSpec response =
        client
            .method(HttpMethod.DELETE)
            .uri("/probe/ok")
            .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
            .exchange();

    response.expectHeader().exists(HttpHeaders.ALLOW);
    problem(response, 405, "method-not-allowed");
  }

  @Test
  void should_answer_406_as_a_problem_when_the_client_accepts_nothing_we_produce() {
    ResponseSpec response =
        client
            .get()
            .uri("/probe/json")
            .accept(MediaType.IMAGE_PNG)
            .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
            .exchange();

    problem(response, 406, "not-acceptable");
  }

  @Test
  void should_answer_429_with_retry_after_in_whole_seconds_when_there_are_too_many_streams() {
    ResponseSpec response = get("/probe/streams");

    response.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "5");
    problem(response, 429, "too-many-streams");
  }

  @Test
  void should_answer_a_plain_500_when_something_unexpected_happens() {
    problem(get("/probe/boom"), 500, "internal-error")
        .jsonPath("$.detail")
        .isEqualTo("An unexpected error occurred");
  }

  @Test
  void should_not_leak_the_exception_or_a_stack_when_the_answer_is_a_500() {
    String raw = get("/probe/boom").expectBody(String.class).returnResult().getResponseBody();

    assertThat(raw)
        .doesNotContain("secret-internal-detail")
        .doesNotContain("IllegalStateException")
        .doesNotContain("at com.")
        .doesNotContain("stackTrace");
  }

  @Test
  void
      should_answer_the_401_of_the_security_chain_when_a_controller_throws_an_authentication_exception() {
    // The chain turns it into its own 401 (with the challenge) before the error handler sees it,
    // which is why the handler has no branch for it.
    ResponseSpec response = get("/probe/stray-authentication");

    response.expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    problem(response, 401, "unauthorized")
        .jsonPath("$.detail")
        .isEqualTo("A valid bearer token is required");
  }

  @Test
  void should_answer_the_correlation_id_in_the_header_when_the_answer_is_a_500() {
    UUID correlationId = UUID.randomUUID();

    client
        .get()
        .uri("/probe/boom")
        .header("X-Correlation-Id", correlationId.toString())
        .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
        .exchange()
        .expectStatus()
        .is5xxServerError()
        .expectHeader()
        .valueEquals("X-Correlation-Id", correlationId.toString());
  }

  @Test
  void should_log_the_same_trace_id_the_body_carries_when_something_unexpected_happens() {
    try (LogCapture log = LogCapture.of(ProblemExceptionHandler.class)) {
      Map<?, ?> body = get("/probe/boom").expectBody(Map.class).returnResult().getResponseBody();

      assertThat(body).isNotNull();
      String traceId = String.valueOf(body.get("traceId"));
      assertThat(traceId).matches(TRACE_ID);
      assertThat(log.events())
          .isNotEmpty()
          .allSatisfy(
              event -> assertThat(event.getMDCPropertyMap()).containsEntry("traceId", traceId));
    }
  }

  @Test
  void should_log_the_stack_for_the_operators_when_something_unexpected_happens() {
    try (LogCapture log = LogCapture.of(ProblemExceptionHandler.class)) {
      get("/probe/boom").expectStatus().is5xxServerError();

      assertThat(log.events())
          .anySatisfy(event -> {
            assertThat(event.getFormattedMessage())
                .contains("Unhandled failure on GET /probe/boom");
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo("secret-internal-detail");
          });
    }
  }

  @Test
  void
      should_carry_the_correlation_id_in_the_header_and_the_trace_id_in_the_body_when_a_request_fails() {
    UUID correlationId = UUID.randomUUID();

    String raw =
        client
            .get()
            .uri("/probe/invalid")
            .header("X-Correlation-Id", correlationId.toString())
            .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
            .exchange()
            .expectHeader()
            .valueEquals("X-Correlation-Id", correlationId.toString())
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();

    // The body carries the trace id (as in catalog and booking); the correlation id stays a header.
    assertThat(raw).contains("\"traceId\"").doesNotContain(correlationId.toString());
  }

  @Test
  void should_use_the_problem_content_type_when_any_kind_of_request_fails() {
    for (String path :
        new String[] {
          "/probe/boom", "/probe/invalid", "/probe/missing", "/probe/streams", "/nothing-here"
        }) {
      get(path).expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }
  }

  // ---- helpers ----

  private ResponseSpec get(String path) {
    return client
        .get()
        .uri(path)
        .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
        .exchange();
  }

  private static WebTestClient.BodyContentSpec problem(
      ResponseSpec response, int status, String slug) {
    return response
        .expectStatus()
        .isEqualTo(status)
        .expectHeader()
        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type")
        .isEqualTo(TYPE + slug)
        .jsonPath("$.status")
        .isEqualTo(status)
        .jsonPath("$.title")
        .isNotEmpty()
        .jsonPath("$.traceId")
        .value(String.class, id -> assertThat(id).matches(TRACE_ID));
  }
}
