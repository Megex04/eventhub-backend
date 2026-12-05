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
 * The contract defines {@code Retry-After} as whole seconds. A wait with a fraction of a second is
 * rounded up: rounding down would send the client back before the time it was asked to wait.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "eventhub.notification.streams.retry-after=1500ms")
@WebTest
class RetryAfterRoundingIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private WebTestClient client;

  @Test
  void should_round_the_retry_after_up_when_it_has_a_fraction_of_a_second() {
    client
        .get()
        .uri("/probe/streams")
        .headers(h -> h.setBearerAuth(TestTokens.forUser(USER)))
        .exchange()
        .expectStatus()
        .isEqualTo(429)
        .expectHeader()
        .valueEquals(HttpHeaders.RETRY_AFTER, "2");
  }
}
