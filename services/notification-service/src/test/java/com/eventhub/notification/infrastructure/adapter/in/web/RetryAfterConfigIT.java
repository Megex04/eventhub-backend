package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * The wait the 429 asks for comes from configuration, not from a constant: a value other than the
 * default must reach the client.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "eventhub.notification.streams.retry-after=7s")
@WebTest
class RetryAfterConfigIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_answer_the_configured_retry_after_when_it_is_not_the_default() {
    client
        .get()
        .uri("/probe/streams")
        .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
        .exchange()
        .expectStatus()
        .isEqualTo(429)
        .expectHeader()
        .valueEquals(HttpHeaders.RETRY_AFTER, "7");
  }
}
