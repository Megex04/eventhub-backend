package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec;

/**
 * The service is an OAuth2 resource server: no token, an expired one, one signed with a key it does
 * not trust, or one whose subject is not a user id, are all a 401 in the same problem+json, and say
 * nothing about why.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class SecurityIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_answer_401_with_a_problem_when_there_is_no_token() {
    ResponseSpec response = client.get().uri("/probe/ok").exchange();

    response.expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    unauthorized(response);
  }

  @Test
  void should_answer_401_when_the_token_is_garbage() {
    ResponseSpec response = get("not-a-jwt");

    response
        .expectHeader()
        .valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
    unauthorized(response);
  }

  @Test
  void should_answer_401_when_the_token_has_expired() {
    unauthorized(get(TestTokens.expired(USER)));
  }

  @Test
  void should_answer_401_when_the_token_is_signed_with_a_key_the_service_does_not_trust() {
    unauthorized(get(TestTokens.signedWithUntrustedKey(USER)));
  }

  @Test
  void should_answer_401_when_the_subject_of_the_token_is_not_a_uuid() {
    unauthorized(get(TestTokens.withSubject("alice")));
  }

  @Test
  void should_answer_401_when_the_subject_of_the_token_is_a_number() {
    unauthorized(get(TestTokens.withSubject("42")));
  }

  @Test
  void should_not_tell_why_the_token_was_rejected_when_it_has_expired() {
    String body =
        get(TestTokens.expired(USER)).expectBody(String.class).returnResult().getResponseBody();

    assertThat(body).doesNotContainIgnoringCase("expired").doesNotContainIgnoringCase("signature");
  }

  @Test
  void should_let_a_valid_token_through_when_the_subject_is_a_uuid() {
    get(TestTokens.forUser(USER)).expectStatus().isOk().expectBody(String.class).isEqualTo("ok");
  }

  @Test
  void should_answer_401_as_a_problem_when_the_route_does_not_exist_and_there_is_no_token() {
    unauthorized(client.get().uri("/api/v1/nothing-here").exchange());
  }

  @Test
  void should_keep_a_token_valid_when_it_expires_only_later() {
    get(TestTokens.forUser(USER, Duration.ofMinutes(1))).expectStatus().isOk();
  }

  // ---- helpers ----

  private ResponseSpec get(String token) {
    return client.get().uri("/probe/ok").headers(h -> h.setBearerAuth(token)).exchange();
  }

  private static void unauthorized(ResponseSpec response) {
    response
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
        .expectHeader()
        .exists("X-Correlation-Id")
        .expectBody()
        .jsonPath("$.type")
        .isEqualTo("https://eventhub.dev/problems/unauthorized")
        .jsonPath("$.title")
        .isEqualTo("Unauthorized")
        .jsonPath("$.status")
        .isEqualTo(401)
        .jsonPath("$.detail")
        .isEqualTo("A valid bearer token is required")
        .jsonPath("$.instance")
        .isNotEmpty()
        .jsonPath("$.traceId")
        .value(String.class, id -> assertThat(id).matches(ProblemHandlerIT.TRACE_ID));
  }
}
