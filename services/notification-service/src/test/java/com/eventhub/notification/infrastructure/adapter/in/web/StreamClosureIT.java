package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import com.eventhub.notification.application.stream.StreamCloseReason;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerStreamClosures;
import com.eventhub.notification.support.GatedRepository;
import com.eventhub.notification.support.GatedRepositoryConfig;
import com.eventhub.notification.support.LogCapture;
import com.eventhub.notification.support.NotificationSeed;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * How a stream ends, seen by the client and by the operator: a failure half way through closes the
 * flow like any other end, with no error event and no stack, and the client that reconnects with
 * its last id gets the rest exactly once. The reason of each closure is counted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Import(GatedRepositoryConfig.class)
@Timeout(60)
class StreamClosureIT extends StreamIT {

  private static final int PENDING = 1_200;
  private static final int PAGE = 500;
  private static final String SECRET = "booking-9f3c-total-4321.09";

  @Autowired private GatedRepository gated;
  @Autowired private DatabaseClient database;
  @Autowired private MeterRegistry registry;
  @Autowired private WebTestClient client;

  @BeforeEach
  void plainRepository() {
    gated.reset();
  }

  // ---- a failure half way through ----

  @Test
  void should_close_cleanly_without_an_error_event_when_the_second_page_of_the_replay_fails() {
    UUID user = UUID.randomUUID();
    NotificationSeed.seed(database, user, PENDING);
    gated.failResumeRead(2, new IllegalStateException(SECRET));

    List<SseClient.Event> received = new ArrayList<>();
    try (SseClient sse = resume(user, 0)) {
      assertThat(sse.status()).isEqualTo(200);
      for (SseClient.Event event = sse.next(); event != null; event = sse.next()) {
        received.add(event);
      }
    }

    // How much of the first page arrived depends on what was in flight when the read failed, so no
    // count is asserted: what arrived is a contiguous, ordered prefix of what was stored, and the
    // second page, whose read failed, never arrived.
    List<Long> cursors =
        received.stream()
            .filter(SseClient.Event::isNotification)
            .map(event -> Long.parseLong(event.id()))
            .toList();
    assertThat(cursors).isNotEmpty().hasSizeLessThanOrEqualTo(PAGE);
    assertThat(cursors).isEqualTo(contiguousFrom(firstCursorOf(user), cursors.size()));
    assertThat(received)
        .allSatisfy(event ->
            assertThat(String.join("\n", event.lines()))
                .doesNotContain(SECRET)
                .doesNotContainIgnoringCase("exception")
                .doesNotContainIgnoringCase("error")
                .doesNotContain("at com."));
  }

  @Test
  void
      should_end_the_response_normally_and_leave_no_message_in_any_log_when_the_second_page_fails() {
    UUID user = UUID.randomUUID();
    NotificationSeed.seed(database, user, PENDING);
    gated.failResumeRead(2, new IllegalStateException(SECRET));
    double before = closed(StreamCloseReason.ERROR);

    try (LogCapture everything = LogCapture.of(org.slf4j.Logger.ROOT_LOGGER_NAME)) {
      endsNormally(user);
      await().atMost(Duration.ofSeconds(10)).until(() -> closed(StreamCloseReason.ERROR) > before);

      // Not the message and not the stack of the failure, in any line of any logger: the client
      // sees a normal end, and so must the logs, which leave the service. A failure that reached
      // the
      // default error handler would be logged there with its message.
      assertThat(everything.events())
          .allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
            assertThat(
                    event.getThrowableProxy() == null
                        ? ""
                        : ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .doesNotContain(SECRET);
          });
      assertThat(everything.events())
          .noneSatisfy(
              event -> assertThat(event.getFormattedMessage()).contains("Unhandled failure"));
    }
  }

  private void endsNormally(UUID user) {
    Flux<String> data =
        client
            .get()
            .uri(STREAM)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .header("Last-Event-ID", "0")
            .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
            .exchange()
            .expectStatus()
            .isOk()
            .returnResult(String.class)
            .getResponseBody();

    // The JDK client takes a connection cut off for the end of the response; a reactive client does
    // not: it fails on one that was aborted. Completing is what proves the server closed it
    // properly.
    StepVerifier.create(data)
        .thenConsumeWhile(item -> true)
        .expectComplete()
        .verify(Duration.ofSeconds(30));
  }

  @Test
  void should_give_the_rest_exactly_once_when_the_client_reconnects_with_its_last_id() {
    UUID user = UUID.randomUUID();
    NotificationSeed.seed(database, user, PENDING);
    gated.failResumeRead(2, new IllegalStateException(SECRET));

    List<Long> cursors = new ArrayList<>();
    try (SseClient sse = resume(user, 0)) {
      for (SseClient.Event event = sse.next(); event != null; event = sse.next()) {
        if (event.isNotification()) {
          cursors.add(Long.parseLong(event.id()));
        }
      }
    }
    long lastId = cursors.getLast();
    try (SseClient again = resume(user, lastId)) {
      again
          .nextNotifications(PENDING - cursors.size())
          .forEach(e -> cursors.add(Long.parseLong(e.id())));
    }

    assertThat(cursors).hasSize(PENDING).doesNotHaveDuplicates().isSorted();
  }

  @Test
  void should_count_the_error_and_log_the_class_and_not_the_message_when_the_second_page_fails() {
    UUID user = UUID.randomUUID();
    NotificationSeed.seed(database, user, PENDING);
    gated.failResumeRead(2, new IllegalStateException(SECRET));
    double before = closed(StreamCloseReason.ERROR);

    try (LogCapture log = LogCapture.of(MicrometerStreamClosures.class);
        SseClient sse = resume(user, 0)) {
      for (SseClient.Event event = sse.next(); event != null; event = sse.next()) {
        // read until the server ends the flow
      }
      await().atMost(Duration.ofSeconds(10)).until(() -> closed(StreamCloseReason.ERROR) > before);

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getFormattedMessage())
                .contains("java.lang.IllegalStateException")
                .doesNotContain(SECRET);
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }

  // ---- the other reasons, over HTTP ----

  @Test
  void should_count_a_client_disconnect_and_free_the_stream_when_the_client_leaves() {
    UUID user = UUID.randomUUID();
    double before = closed(StreamCloseReason.CLIENT_DISCONNECT);
    double open = openStreams();

    SseClient sse = open(user);
    assertThat(openStreams()).isEqualTo(open + 1);
    sse.close();

    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> closed(StreamCloseReason.CLIENT_DISCONNECT) > before && openStreams() == open);
  }

  @Test
  void should_close_the_stream_and_count_the_expiry_when_the_token_expires() {
    UUID user = UUID.randomUUID();
    double before = closed(StreamCloseReason.TOKEN_EXPIRED);

    try (SseClient sse = SseClient.open(port, TestTokens.forUser(user, Duration.ofSeconds(3)))) {
      assertThat(sse.status()).isEqualTo(200);
      SseClient.Event last = null;
      for (SseClient.Event event = sse.next(); event != null; event = sse.next()) {
        last = event;
      }
      // The flow ended by itself, at the exp of the token, not because of an error.
      assertThat(last).isNotNull();
      assertThat(last.isComment()).isTrue();
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> closed(StreamCloseReason.TOKEN_EXPIRED) > before);
  }

  // ---- helpers ----

  /** The lowest cursor the user has: what a stream resumed from 0 must start with. */
  private long firstCursorOf(UUID user) {
    return database
        .sql("SELECT min(cursor) AS first FROM notification WHERE user_id = $1")
        .bind(0, user)
        .map(row -> row.get("first", Long.class))
        .one()
        .block();
  }

  private static List<Long> contiguousFrom(long first, int count) {
    return java.util.stream.LongStream.range(first, first + count).boxed().toList();
  }

  private double closed(StreamCloseReason reason) {
    return registry
        .get("notification.stream.closed")
        .tag("reason", MicrometerStreamClosures.label(reason))
        .counter()
        .count();
  }

  private double openStreams() {
    return registry.get("notification.stream.open").gauge().value();
  }
}
