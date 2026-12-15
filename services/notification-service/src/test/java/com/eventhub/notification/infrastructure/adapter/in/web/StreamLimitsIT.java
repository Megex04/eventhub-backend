package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.CONTRACT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * At most five streams per user, over real HTTP: the sixth is a 429 that says when to come back,
 * and a slot comes back whenever its stream ends, however the client leaves.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Timeout(60)
class StreamLimitsIT extends StreamIT {

  private static final int MAX = 5;

  @Autowired private MeterRegistry registry;

  @Test
  void
      should_answer_429_with_retry_after_and_conform_to_the_contract_when_the_sixth_stream_opens() {
    UUID user = UUID.randomUUID();
    List<SseClient> open = openMany(user, MAX);
    try (SseClient sixth = open(user)) {
      String body = sixth.body();

      assertThat(sixth.status()).isEqualTo(429);
      assertThat(sixth.headers().firstValue("Retry-After")).contains("5");
      CONTRACT.assertConforms("GET", STREAM, 429, sixth.headers().map(), body);
      assertThat(body).contains("\"type\":\"https://eventhub.dev/problems/too-many-streams\"");
    } finally {
      open.forEach(SseClient::close);
    }
  }

  @Test
  void should_not_count_the_streams_of_one_user_against_another_when_the_first_is_at_the_limit() {
    List<SseClient> open = openMany(UUID.randomUUID(), MAX);
    try (SseClient other = open(UUID.randomUUID())) {
      assertThat(other.status()).isEqualTo(200);
    } finally {
      open.forEach(SseClient::close);
    }
  }

  @Test
  void should_open_again_when_the_client_closes_one_of_its_streams() {
    UUID user = UUID.randomUUID();
    List<SseClient> open = openMany(user, MAX);
    open.getFirst().close();
    try {
      // The slot is given back when the server notices the cancellation, a moment after the close.
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            try (SseClient again = open(user)) {
              assertThat(again.status()).isEqualTo(200);
            }
          });
    } finally {
      open.forEach(SseClient::close);
    }
  }

  @Test
  void should_hold_no_slot_and_report_no_open_stream_when_every_client_has_left() {
    // The server frees a slot a moment after its client closes, so the streams of the previous test
    // may still be on the gauge: the starting point is taken once the gauge is at rest.
    await().atMost(Duration.ofSeconds(10)).until(() -> openStreams() == 0);
    double before = openStreams();
    UUID user = UUID.randomUUID();
    List<SseClient> open = openMany(user, MAX);
    assertThat(openStreams()).isEqualTo(before + MAX);

    open.forEach(SseClient::close);

    await().atMost(Duration.ofSeconds(10)).until(() -> openStreams() == before);
    try (SseClient fresh = open(user)) {
      assertThat(fresh.status()).isEqualTo(200);
    }
  }

  // ---- helpers ----

  private List<SseClient> openMany(UUID user, int count) {
    List<SseClient> open = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      SseClient sse = open(user);
      assertThat(sse.status()).isEqualTo(200);
      open.add(sse);
    }
    return open;
  }

  private double openStreams() {
    return registry.get("notification.stream.open").gauge().value();
  }
}
