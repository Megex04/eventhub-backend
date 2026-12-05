package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.CONTRACT;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.Conformance;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/** What goes over the wire: the headers, and the lines of each event. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Timeout(30)
class StreamFormatIT extends StreamIT {

  @Autowired private WebTestClient client;

  @Test
  void should_answer_an_event_stream_that_proxies_do_not_buffer_when_the_stream_opens() {
    try (SseClient sse = open(UUID.randomUUID())) {
      assertThat(sse.status()).isEqualTo(200);
      assertThat(sse.headers().firstValue("Content-Type"))
          .hasValueSatisfying(type -> assertThat(type).startsWith("text/event-stream"));
      assertThat(sse.headers().firstValue("Cache-Control")).contains("no-cache");
      assertThat(sse.headers().firstValue("X-Accel-Buffering")).contains("no");
      SseClient.Event first = sse.next();
      CONTRACT.assertConforms(
          "GET", STREAM, 200, sse.headers().map(), String.join("\n", first.lines()));
    }
  }

  @Test
  void should_not_compress_the_stream_when_the_client_accepts_gzip() {
    try (SseClient sse =
        SseClient.open(
            port, TestTokens.forUser(UUID.randomUUID()), Map.of("Accept-Encoding", "gzip"))) {
      assertThat(sse.status()).isEqualTo(200);
      assertThat(sse.headers().firstValue("Content-Encoding")).isEmpty();
    }
  }

  @Test
  void should_write_the_id_the_event_and_one_line_of_data_when_a_notification_is_published() {
    UUID user = UUID.randomUUID();
    try (SseClient sse = open(user)) {
      Notification published = recorder.expired(user);

      SseClient.Event event = sse.nextNotifications(1).getFirst();

      assertThat(event.lines()).hasSize(3);
      assertThat(event.lines().get(0)).isEqualTo("id: " + published.cursor());
      assertThat(event.lines().get(1)).isEqualTo("event: notification");
      assertThat(event.lines().get(2)).startsWith("data:");
      assertThat(event.id()).isEqualTo(Long.toString(published.cursor()));
      assertThat(event.singleData()).startsWith("{").endsWith("}").doesNotContain("\n");
    }
  }

  @Test
  void should_match_the_notification_schema_when_it_reads_the_data_of_each_event() {
    UUID user = UUID.randomUUID();
    try (SseClient sse = open(user)) {
      Notification first = recorder.expired(user);
      Notification second = recorder.expired(user);

      List<SseClient.Event> events = sse.nextNotifications(2);

      assertThat(events).hasSize(2);
      events.forEach(event -> CONTRACT.assertSchemaConforms("Notification", event.singleData()));
      assertThat(events.get(0).singleData()).contains(first.id().toString());
      assertThat(events.get(1).singleData()).contains(second.id().toString());
    }
  }

  @Test
  void should_write_the_same_json_as_the_rest_api_when_it_serializes_a_notification() {
    UUID user = UUID.randomUUID();
    try (SseClient sse = open(user)) {
      Notification published = recorder.expired(user);
      String data = sse.nextNotifications(1).getFirst().singleData();

      String page =
          client
              .get()
              .uri("/api/v1/notifications")
              .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
              .exchange()
              .expectBody(String.class)
              .returnResult()
              .getResponseBody();

      // The same mapper, so the same bytes: field order, dates and the payload included.
      assertThat(page).contains(data);
      assertThat(data).contains(published.id().toString());
    }
  }

  @Test
  void should_answer_406_as_a_problem_that_conforms_when_the_client_accepts_only_json() {
    String body =
        Conformance.conforms(
            client
                .get()
                .uri(STREAM)
                .accept(MediaType.APPLICATION_JSON)
                .headers(h -> h.setBearerAuth(TestTokens.forUser(UUID.randomUUID())))
                .exchange(),
            406);

    assertThat(body).contains("\"type\":\"https://eventhub.dev/problems/not-acceptable\"");
  }
}
