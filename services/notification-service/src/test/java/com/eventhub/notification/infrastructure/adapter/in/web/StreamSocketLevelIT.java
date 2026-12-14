package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.application.stream.StreamCloseReason;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.infrastructure.adapter.out.live.MicrometerStreamClosures;
import com.eventhub.notification.support.NotificationFixtures;
import com.eventhub.notification.support.RawSseSocket;
import com.eventhub.notification.support.SmallSocketBuffers;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * What only a real socket can show: a client with a tiny receive buffer that stops reading, a
 * second user who must not notice, and a client that asks for a stream and leaves before the server
 * subscribes. Buffers are shrunk on both ends; the operating system may round them, so every
 * assertion is about properties (order, isolation, release), never about counts of events.
 *
 * <p>{@code subscribe-within} is shortened to 2 s: a client that leaves right away is often only
 * recovered on Linux by that guard, whose default (15 s) equals the wait of the abandoned-request
 * test. Well below the wait, the test checks the guard instead of racing it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "eventhub.notification.streams.live-buffer-capacity=50",
      "eventhub.notification.streams.subscribe-within=2s"
    })
@WebTest
@Import(SmallSocketBuffers.class)
@Timeout(60)
class StreamSocketLevelIT extends StreamIT {

  private static final Logger log = LoggerFactory.getLogger(StreamSocketLevelIT.class);
  private static final Duration OVERFLOW_BUDGET = Duration.ofSeconds(15);
  private static final long ALICE_FIRST = 1_000_000_000L;
  private static final long BOB_FIRST = 2_000_000_000L;
  private static final int MAX_STREAMS = 5;
  private static final int BOB_ROUNDS = 20;
  private static final int ABANDONED_REQUESTS = 60;
  private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private MeterRegistry registry;

  @Test
  void
      should_overflow_within_the_budget_and_keep_an_ordered_prefix_when_a_raw_client_stops_reading() {
    UUID alice = UUID.randomUUID();
    AtomicLong next = new AtomicLong(ALICE_FIRST);
    double before = overflows();
    long started = System.nanoTime();

    try (RawSseSocket raw = RawSseSocket.open(port, TestTokens.forUser(alice), 1024)) {
      assertThat(raw.awaitHeaders(10_000)).startsWith("HTTP/1.1 200");
      log.info("receive buffer asked 1024, granted {}", raw.receiveBufferBytes());
      await()
          .atMost(OVERFLOW_BUDGET)
          .pollInterval(Duration.ofMillis(20))
          .until(() -> {
            publish(alice, next, 500);
            return overflows() > before;
          });
      Duration took = Duration.ofNanos(System.nanoTime() - started);
      log.info(
          "overflow after {} ms, {} notifications published",
          took.toMillis(),
          next.get() - ALICE_FIRST);
      assertThat(took).isLessThan(OVERFLOW_BUDGET);

      List<Long> cursors = raw.readCursorsUntilEnd(10_000);

      assertThat(cursors).isNotEmpty();
      assertThat(cursors)
          .isEqualTo(LongStream.range(ALICE_FIRST, ALICE_FIRST + cursors.size()).boxed().toList());
      assertThat(cursors.getLast()).isLessThan(next.get());
    }
  }

  @Test
  void should_deliver_everything_to_bob_without_delay_when_alice_overflows() {
    UUID alice = UUID.randomUUID();
    UUID bob = UUID.randomUUID();
    AtomicLong aliceNext = new AtomicLong(ALICE_FIRST);
    AtomicLong bobNext = new AtomicLong(BOB_FIRST);
    double before = overflows();
    Map<Long, Long> publishedAt = new ConcurrentHashMap<>();
    List<Long> delaysMillis = new ArrayList<>();
    List<Long> received = new ArrayList<>();

    try (RawSseSocket silent = RawSseSocket.open(port, TestTokens.forUser(alice), 1024);
        SseClient fast = open(bob)) {
      assertThat(silent.awaitHeaders(10_000)).startsWith("HTTP/1.1 200");
      assertThat(fast.status()).isEqualTo(200);
      long deadline = System.nanoTime() + OVERFLOW_BUDGET.toNanos();
      // Per round: a burst for Alice, then a few for Bob that he must have before the next round,
      // so Bob's own buffer never holds more than a few and what is measured is his delay.
      for (int round = 0;
          (round < BOB_ROUNDS || overflows() == before) && System.nanoTime() < deadline;
          round++) {
        publish(alice, aliceNext, 500);
        publishForBob(bob, bobNext, 3, publishedAt);
        for (SseClient.Event event : fast.nextNotifications(3)) {
          long cursor = Long.parseLong(event.id());
          delaysMillis.add((System.nanoTime() - publishedAt.get(cursor)) / 1_000_000);
          received.add(cursor);
        }
      }

      assertThat(overflows()).as("alice overflowed and bob did not").isEqualTo(before + 1);
      assertThat(received).isEqualTo(LongStream.range(BOB_FIRST, bobNext.get()).boxed().toList());
      long worst = delaysMillis.stream().mapToLong(Long::longValue).max().orElseThrow();
      log.info("bob received {} in order, worst delay {} ms", received.size(), worst);
      assertThat(worst).isLessThan(2_000);
      assertThat(silent.readCursorsUntilEnd(10_000)).isNotEmpty();
    }
  }

  @Test
  void should_release_every_slot_when_the_client_asks_for_a_stream_and_leaves_at_once() {
    UUID user = UUID.randomUUID();
    double openBefore = openStreams();
    double closedBefore = closedStreams();

    // The client leaves right after sending the request, after waits from none to a few
    // milliseconds: some requests die before the server looks at them, others after it took the
    // slot and before anything subscribed to the response. Whichever happens, the slot must return.
    for (int i = 0; i < ABANDONED_REQUESTS; i++) {
      RawSseSocket gone = RawSseSocket.open(port, TestTokens.forUser(user), 1024);
      LockSupport.parkNanos(Duration.ofMillis(i % 10).toNanos());
      gone.close();
    }

    await().atMost(Duration.ofSeconds(15)).until(() -> openStreams() == openBefore);
    double counted = closedStreams() - closedBefore;
    log.info(
        "{} abandoned requests; {} reached the point of being counted as closed",
        ABANDONED_REQUESTS,
        counted);
    // Not an exact number (it depends on how far each request got), but never zero: if no request
    // reached the stream code, the open gauge returning to its start would prove nothing.
    assertThat(counted).as("closures counted for the abandoned requests").isGreaterThanOrEqualTo(1);
    List<SseClient> again = new ArrayList<>();
    try {
      for (int i = 0; i < MAX_STREAMS; i++) {
        SseClient sse = open(user);
        assertThat(sse.status()).isEqualTo(200);
        again.add(sse);
      }
    } finally {
      again.forEach(SseClient::close);
    }
  }

  // ---- helpers ----

  private void publish(UUID user, AtomicLong next, int count) {
    for (int i = 0; i < count; i++) {
      notify(user, next.getAndIncrement());
    }
  }

  private void publishForBob(UUID user, AtomicLong next, int count, Map<Long, Long> publishedAt) {
    for (int i = 0; i < count; i++) {
      long cursor = next.getAndIncrement();
      publishedAt.put(cursor, System.nanoTime());
      notify(user, cursor);
    }
  }

  /** Straight to the broadcaster: no database, so a large number costs nothing. */
  private void notify(UUID user, long cursor) {
    Notification notification =
        Notification.restore(
            UUID.randomUUID(), cursor, user, NotificationFixtures.expired(NOW), NOW, null);
    broadcaster.publish(notification).block();
  }

  private double overflows() {
    return registry
        .get("notification.stream.closed")
        .tag("reason", MicrometerStreamClosures.label(StreamCloseReason.OVERFLOW))
        .counter()
        .count();
  }

  private double closedStreams() {
    return registry.find("notification.stream.closed").counters().stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private double openStreams() {
    return registry.get("notification.stream.open").gauge().value();
  }
}
