package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * A request with no active observation (here, the server's request observation is switched off) is
 * still answered with the same problem+json, only without a {@code traceId}: the contract makes it
 * optional, and an id of zeros would send an operator looking for nothing.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "management.observations.enable.http.server.requests=false")
@WebTest
class NoObservationIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_answer_the_500_without_a_trace_id_when_the_request_is_not_observed() {
    String body =
        client
            .get()
            .uri("/probe/boom")
            .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
            .exchange()
            .expectStatus()
            .is5xxServerError()
            .expectHeader()
            .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();

    assertThat(body).contains("\"type\"").doesNotContain("traceId");
  }

  @Test
  void should_answer_the_401_without_a_trace_id_when_the_request_is_not_observed() {
    String body =
        client
            .get()
            .uri("/probe/ok")
            .exchange()
            .expectStatus()
            .isUnauthorized()
            .expectHeader()
            .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();

    assertThat(body).contains("\"type\"").doesNotContain("traceId");
  }
}
