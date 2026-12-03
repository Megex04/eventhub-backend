package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.infrastructure.adapter.out.live.StreamsShutdown;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import com.eventhub.notification.support.SseClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * From the broker to the browser: a booking event published to the exchange becomes a row and, if a
 * stream is open, an event on it. Real RabbitMQ, real PostgreSQL, real HTTP.
 */
class BookingEventsEndToEndIT extends BrokerIT {

  private static final String SECRET = "SECRET-FIELD-VALUE-9001";
  private static final Path CONTRACTS = Path.of("../../contracts/events");

  /** What a notification shows of itself, whatever it is made of. */
  private static final Set<String> NOTIFICATION_FIELDS =
      Set.of("id", "cursor", "type", "payload", "createdAt", "readAt");

  @Autowired private JsonMapper json;
  @Autowired private StreamsShutdown streamsShutdown;

  @Value("${server.shutdown}")
  private String shutdownMode;

  private static final BiFunction<UUID, UUID, Event> CONFIRMED = BookingEvents::confirmed;

  static Stream<Arguments> notifying() {
    return Stream.of(
        Arguments.of("booking-confirmed", (BiFunction<UUID, UUID, Event>) BookingEvents::confirmed),
        Arguments.of("booking-expired", (BiFunction<UUID, UUID, Event>) BookingEvents::expired),
        Arguments.of("booking-cancelled", (BiFunction<UUID, UUID, Event>) BookingEvents::cancelled),
        Arguments.of(
            "booking-payment-refunded",
            (BiFunction<UUID, UUID, Event>) BookingEvents::paymentRefunded));
  }

  // ---- the whole way ----

  @Test
  void should_deliver_the_event_on_the_open_stream_when_it_is_published_to_the_exchange() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    try (SseClient stream = open(user)) {
      send(event.routingKey(), event.body());

      SseClient.Event received = stream.nextNotifications(1).getFirst();

      List<Notification> rows = notificationsOf(user);
      assertThat(rows).hasSize(1);
      assertThat(received.id()).isEqualTo(Long.toString(rows.getFirst().cursor()));
      JsonNode data = json.readTree(received.singleData());
      assertThat(data.path("id").asString()).isEqualTo(rows.getFirst().id().toString());
      assertThat(data.path("type").asString()).isEqualTo("BOOKING_CONFIRMED");
      assertThat(data.path("payload").path("bookingId").asString()).isEqualTo(bookingIdOf(event));
    }
  }

  // ---- idempotence ----

  @Test
  void should_store_and_publish_once_when_the_same_message_arrives_twice() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    Event marker = BookingEvents.expired(UUID.randomUUID(), user);
    try (SseClient stream = open(user)) {
      send(event.routingKey(), event.body());
      send(event.routingKey(), event.body());
      await().atMost(PATIENCE).until(() -> delta(Outcome.DUPLICATE) == 1);
      send(marker.routingKey(), marker.body());

      List<SseClient.Event> received = stream.nextNotifications(2);

      List<Notification> rows = notificationsOf(user);
      assertThat(rows).as("one row for the message and one for the marker").hasSize(2);
      assertThat(received.stream().map(SseClient.Event::id).toList())
          .as("a second publication of the first would show it twice")
          .containsExactlyElementsOf(cursorsOf(rows));
    }
  }

  /**
   * The process dies, or the acknowledgement is lost, after the commit: the broker delivers again,
   * the duplicate is detected and nothing is published again. The live copy was already sent by the
   * first attempt; had no stream been open then, the client would get it on reconnecting (best
   * effort, ADR 0010).
   */
  @Test
  void should_detect_the_duplicate_and_not_publish_again_when_it_fails_after_the_commit() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    Event marker = BookingEvents.expired(UUID.randomUUID(), user);
    scripted.failAfterTheWork(event.messageId().toString(), 1);
    try (SseClient stream = open(user)) {
      send(event.routingKey(), event.body());
      await().atMost(PATIENCE).until(() -> delta(Outcome.DUPLICATE) == 1);
      send(marker.routingKey(), marker.body());

      List<SseClient.Event> received = stream.nextNotifications(2);

      // The first attempt stored the row and then failed (counted as failed), the redelivery found
      // it (duplicate), and only the marker was recorded by an attempt that finished well.
      await().atMost(PATIENCE).until(() -> delta(Outcome.RECORDED) == 1);
      assertThat(delta(Outcome.FAILED)).isEqualTo(1);
      assertThat(scripted.attempts(event.messageId().toString())).isEqualTo(2);
      List<Notification> rows = notificationsOf(user);
      assertThat(rows).hasSize(2);
      assertThat(received.stream().map(SseClient.Event::id).toList())
          .containsExactlyElementsOf(cursorsOf(rows));
      assertThat(deltaDead()).isZero();
    }
  }

  // ---- order and concurrency ----

  @Test
  void should_store_and_deliver_in_the_order_published_when_there_are_several_messages() {
    UUID user = UUID.randomUUID();
    List<Event> sent = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      sent.add(BookingEvents.confirmed(UUID.randomUUID(), user));
    }
    try (SseClient stream = open(user)) {
      sent.forEach(event -> send(event.routingKey(), event.body()));

      List<SseClient.Event> received = stream.nextNotifications(sent.size());

      List<String> stored = storedPayloads(user);
      assertThat(stored).hasSize(sent.size());
      for (int i = 0; i < sent.size(); i++) {
        assertThat(stored.get(i)).as("row " + i).contains(bookingIdOf(sent.get(i)));
      }
      List<Long> cursors = received.stream().map(event -> Long.parseLong(event.id())).toList();
      assertThat(cursors).isSorted().doesNotHaveDuplicates();
    }
  }

  @Test
  void should_never_run_two_messages_at_once_when_several_are_waiting() {
    UUID user = UUID.randomUUID();
    scripted.beSlow(java.time.Duration.ofMillis(150));
    for (int i = 0; i < 6; i++) {
      Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
      send(event.routingKey(), event.body());
    }

    await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsOf(user)).hasSize(6));

    assertThat(scripted.mostConcurrentCalls())
        .as("the cursor order is the commit order only with a single writer")
        .isEqualTo(1);
  }

  // ---- shutdown ----

  @Test
  void should_finish_the_message_in_flight_when_the_consumer_is_stopped() throws Exception {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    CompletableFuture<Void> gate = scripted.holdAtTheGate(event.messageId().toString());
    send(event.routingKey(), event.body());
    assertThat(scripted.enteredTheUseCase(event.messageId().toString()).await(30, TimeUnit.SECONDS))
        .as("the message is in flight")
        .isTrue();

    CompletableFuture<Void> stopping = CompletableFuture.runAsync(() -> bindings.stop(BINDING));
    gate.complete(null);
    stopping.get(30, TimeUnit.SECONDS);

    await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsOf(user)).hasSize(1));
    assertThat(scripted.attempts(event.messageId().toString()))
        .as("not delivered again")
        .isEqualTo(1);
    assertThat(queued()).as("acknowledged, so not left in the queue").isZero();
    assertThat(deltaDead()).isZero();
  }

  @Test
  void should_close_the_streams_before_the_web_server_waits_for_them_when_the_service_stops() {
    assertThat(shutdownMode).isEqualTo("graceful");
    assertThat(streamsShutdown.isRunning()).isTrue();
    assertThat(streamsShutdown.getPhase())
        .as("a higher phase stops first: before the graceful shutdown of the server")
        .isGreaterThan(org.springframework.context.SmartLifecycle.DEFAULT_PHASE - 1024);
  }

  // ---- who sees what ----

  @Test
  void should_not_show_one_users_message_on_the_stream_of_another_when_both_are_connected() {
    UUID alice = UUID.randomUUID();
    UUID bob = UUID.randomUUID();
    Event forAlice = BookingEvents.confirmed(UUID.randomUUID(), alice);
    Event forBob = BookingEvents.expired(UUID.randomUUID(), bob);
    try (SseClient aliceStream = open(alice);
        SseClient bobStream = open(bob)) {
      send(forAlice.routingKey(), forAlice.body());
      SseClient.Event toAlice = aliceStream.nextNotifications(1).getFirst();
      send(forBob.routingKey(), forBob.body());
      SseClient.Event toBob = bobStream.nextNotifications(1).getFirst();

      assertThat(toAlice.singleData()).contains(notificationsOf(alice).getFirst().id().toString());
      assertThat(toBob.singleData()).contains(notificationsOf(bob).getFirst().id().toString());
      assertThat(toBob.singleData())
          .as("Bob's first event is his own, not Alice's")
          .doesNotContain(notificationsOf(alice).getFirst().id().toString())
          .doesNotContain(bookingIdOf(forAlice));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notifying")
  void should_store_it_for_the_user_the_schema_names_when_the_event_is_published(
      String schema, BiFunction<UUID, UUID, Event> build) throws Exception {
    JsonNode data = schemaDataOf(schema);
    assertThat(requiredOf(data)).as("the schema requires the user").contains("userId");
    UUID user = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    Event event = build.apply(UUID.randomUUID(), user);
    assertThat(json.readTree(event.json()).path("data").path("userId").asString())
        .isEqualTo(user.toString());

    send(event.routingKey(), event.body());

    await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsOf(user)).hasSize(1));
    assertThat(notificationsOf(other)).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notifying")
  void should_show_only_whitelisted_fields_when_the_event_carries_more(
      String schema, BiFunction<UUID, UUID, Event> build) throws Exception {
    Set<String> allowed = propertiesOf(schemaDataOf(schema));
    UUID user = UUID.randomUUID();
    Event event = build.apply(UUID.randomUUID(), user);
    String extended =
        event
            .json()
            .replace("\"producer\"", "\"internalNote\": \"" + SECRET + "\", \"producer\"")
            .replace("\"bookingId\"", "\"cardNumber\": \"" + SECRET + "\", \"bookingId\"");
    try (SseClient stream = open(user)) {
      send(event.routingKey(), extended.getBytes(StandardCharsets.UTF_8));

      SseClient.Event received = stream.nextNotifications(1).getFirst();

      JsonNode shown = json.readTree(received.singleData());
      assertThat(shown.propertyNames()).isSubsetOf(NOTIFICATION_FIELDS);
      assertThat(shown.path("payload").propertyNames()).isSubsetOf(allowed);
      assertThat(received.singleData()).doesNotContain(SECRET);
    }
  }

  // ---- resuming ----

  @Test
  void should_resume_after_what_was_processed_when_the_client_reconnects_with_last_event_id() {
    UUID user = UUID.randomUUID();
    List<Event> sent = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      sent.add(BookingEvents.confirmed(UUID.randomUUID(), user));
      send(sent.getLast().routingKey(), sent.getLast().body());
    }
    await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsOf(user)).hasSize(3));
    List<Long> cursors = cursorsOf(notificationsOf(user)).stream().map(Long::parseLong).toList();
    Event live = BookingEvents.expired(UUID.randomUUID(), user);

    try (SseClient stream = resume(user, cursors.getFirst())) {
      send(live.routingKey(), live.body());

      List<SseClient.Event> received = stream.nextNotifications(3);

      List<Notification> rows = notificationsOf(user);
      assertThat(received.stream().map(SseClient.Event::id).toList())
          .as("the two missed, then the live one, with no gap and no repeat")
          .containsExactly(
              Long.toString(cursors.get(1)),
              Long.toString(cursors.get(2)),
              Long.toString(rows.getLast().cursor()));
    }
  }

  // ---- helpers ----

  private String bookingIdOf(Event event) {
    return json.readTree(event.json()).path("data").path("bookingId").asString();
  }

  private static List<String> cursorsOf(List<Notification> rows) {
    return rows.stream().map(row -> Long.toString(row.cursor())).toList();
  }

  private JsonNode schemaDataOf(String schema) throws Exception {
    String text = Files.readString(CONTRACTS.resolve(schema + ".v1.schema.json"));
    return json.readTree(text).path("allOf").get(1).path("properties").path("data");
  }

  private static Set<String> requiredOf(JsonNode data) {
    Set<String> names = new TreeSet<>();
    data.path("required").forEach(name -> names.add(name.asString()));
    return names;
  }

  private static Set<String> propertiesOf(JsonNode data) {
    return new TreeSet<>(data.path("properties").propertyNames());
  }
}
