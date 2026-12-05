package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.domain.BookingEventMapping.Outcome.Reason;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import com.eventhub.notification.support.LogCapture;
import com.eventhub.notification.support.NotificationFixtures;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * The consumer against a fake use case: what it hands over, what it waits for, what it rethrows,
 * what it counts and what it never writes to the log.
 */
class BookingEventsConsumerTest {

  private static final Duration SMALL_TIMEOUT = Duration.ofMillis(100);
  private static final int MAX_ATTEMPTS = 5;
  private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

  private final MeterRegistry registry = new SimpleMeterRegistry();

  private BookingEventsConsumer consumer(RecordNotificationUseCase useCase, Duration timeout) {
    return new BookingEventsConsumer(
        JsonMapper.builder().build(),
        useCase,
        new com.eventhub.notification.infrastructure.config.NotificationProperties(
            new com.eventhub.notification.infrastructure.config.NotificationProperties.Streams(
                5,
                500,
                1000,
                Duration.ofSeconds(20),
                Duration.ofSeconds(15),
                Duration.ofSeconds(5)),
            new com.eventhub.notification.infrastructure.config.NotificationProperties.Messaging(
                timeout)),
        new BookingEventsMetrics(registry),
        MAX_ATTEMPTS);
  }

  private double consumed(String outcome) {
    return registry.get("notification.messages.consumed").tag("outcome", outcome).counter().count();
  }

  private double deadLettered() {
    return registry.get("notification.messages.dead.lettered").counter().count();
  }

  private static Result recorded() {
    return new Result.Recorded(
        Notification.restore(
            UUID.randomUUID(), 1, UUID.randomUUID(), NotificationFixtures.expired(NOW), NOW, null));
  }

  static Stream<Arguments> events() {
    return Stream.of(
            BookingEvents.confirmed(),
            BookingEvents.expired(),
            BookingEvents.cancelled(),
            BookingEvents.paymentRefunded())
        .map(event -> Arguments.of(event.type(), event));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_hand_the_command_to_the_use_case_when_the_event_arrives(String type, Event event) {
    List<Command> received = new ArrayList<>();
    BookingEventsConsumer consumer =
        consumer(
            command -> {
              received.add(command);
              return Mono.just(new Result.Duplicate());
            },
            Duration.ofSeconds(5));

    consumer.handle(event.body(), 1);

    assertThat(received).hasSize(1);
    assertThat(received.getFirst().messageId()).isEqualTo(event.messageId().toString());
    assertThat(received.getFirst().type()).isEqualTo(type);
    assertThat(received.getFirst().data().get("userId")).isEqualTo(event.userId().toString());
  }

  // ---- what each outcome counts ----

  @Test
  void should_count_recorded_when_the_use_case_stores_the_notification() {
    consumer(command -> Mono.just(recorded()), Duration.ofSeconds(5))
        .handle(BookingEvents.confirmed().body(), 1);

    assertThat(consumed("recorded")).isEqualTo(1);
    assertThat(deadLettered()).isZero();
  }

  @Test
  void should_count_duplicate_when_the_use_case_already_had_the_notification() {
    consumer(command -> Mono.just(new Result.Duplicate()), Duration.ofSeconds(5))
        .handle(BookingEvents.confirmed().body(), 1);

    assertThat(consumed("duplicate")).isEqualTo(1);
  }

  @Test
  void should_count_ignored_and_not_fail_when_the_event_does_not_notify() {
    consumer(
            command ->
                Mono.just(new Result.Ignored("BookingCreated", Reason.NO_NOTIFICATION_FOR_TYPE)),
            Duration.ofSeconds(5))
        .handle(BookingEvents.created().body(), 1);

    assertThat(consumed("ignored")).isEqualTo(1);
    assertThat(deadLettered()).isZero();
  }

  @Test
  void should_count_poison_and_rethrow_when_the_body_is_not_json() {
    BookingEventsConsumer consumer = consumer(command -> Mono.empty(), Duration.ofSeconds(5));

    assertThatThrownBy(() -> consumer.handle("not json at all".getBytes(), 1))
        .isInstanceOf(PoisonMessageException.class);

    assertThat(consumed("poison")).isEqualTo(1);
    assertThat(deadLettered()).isZero();
  }

  @Test
  void should_count_poison_and_rethrow_when_a_required_field_of_a_known_type_is_invalid() {
    InvalidValueException invalid = new InvalidValueException("userId", "userId must be a UUID");
    BookingEventsConsumer consumer =
        consumer(command -> Mono.error(invalid), Duration.ofSeconds(5));

    assertThatThrownBy(() -> consumer.handle(BookingEvents.confirmed().body(), 1))
        .isSameAs(invalid);

    assertThat(consumed("poison")).isEqualTo(1);
  }

  @Test
  void should_count_failed_and_rethrow_when_the_use_case_fails() {
    IllegalStateException failure = new IllegalStateException("database down");
    BookingEventsConsumer consumer =
        consumer(command -> Mono.error(failure), Duration.ofSeconds(5));

    assertThatThrownBy(() -> consumer.handle(BookingEvents.confirmed().body(), 1))
        .isSameAs(failure);

    assertThat(consumed("failed")).isEqualTo(1);
    assertThat(consumed("poison")).isZero();
  }

  @Test
  @Timeout(10)
  void should_count_failed_and_cancel_the_work_when_the_use_case_never_emits() {
    AtomicBoolean cancelled = new AtomicBoolean();
    BookingEventsConsumer consumer =
        consumer(
            command -> Mono.<Result>never().doOnCancel(() -> cancelled.set(true)), SMALL_TIMEOUT);

    assertThatThrownBy(() -> consumer.handle(BookingEvents.confirmed().body(), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Timeout on blocking read");

    assertThat(cancelled).isTrue();
    assertThat(consumed("failed")).isEqualTo(1);
  }

  // ---- dead letters ----

  @Test
  void should_count_a_dead_letter_on_the_first_attempt_when_the_version_is_unknown() {
    BookingEventsConsumer consumer = consumer(command -> Mono.empty(), Duration.ofSeconds(5));
    byte[] v2 =
        BookingEvents.confirmed().json().replace("\"version\": 1", "\"version\": 2").getBytes();

    assertThatThrownBy(() -> consumer.handle(v2, 1))
        .isInstanceOf(UnsupportedVersionException.class);

    assertThat(consumed("poison")).isEqualTo(1);
    assertThat(deadLettered()).isEqualTo(1);
  }

  @Test
  void should_count_a_dead_letter_only_on_the_last_attempt_when_the_failure_is_retried() {
    BookingEventsConsumer consumer =
        consumer(command -> Mono.error(new IllegalStateException("down")), Duration.ofSeconds(5));
    byte[] body = BookingEvents.confirmed().body();

    for (int attempt = 1; attempt < MAX_ATTEMPTS; attempt++) {
      int current = attempt;
      assertThatThrownBy(() -> consumer.handle(body, current))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThat(deadLettered()).isZero();

    assertThatThrownBy(() -> consumer.handle(body, MAX_ATTEMPTS))
        .isInstanceOf(IllegalStateException.class);

    assertThat(deadLettered()).isEqualTo(1);
    assertThat(consumed("failed")).isEqualTo(MAX_ATTEMPTS);
  }

  @Test
  void should_start_every_counter_at_zero_when_the_consumer_is_created() {
    consumer(command -> Mono.empty(), Duration.ofSeconds(5));

    for (String outcome : List.of("recorded", "duplicate", "ignored", "poison", "failed")) {
      assertThat(consumed(outcome)).as(outcome).isZero();
    }
    assertThat(deadLettered()).isZero();
  }

  // ---- what is never logged ----

  @Test
  void should_log_nothing_of_the_payload_when_the_json_is_broken() {
    String secret = "SECRET-PAYLOAD-VALUE-4711";
    byte[] broken = ("{\"messageId\": \"" + secret + "\", \"type\": ").getBytes();
    BookingEventsConsumer consumer = consumer(command -> Mono.empty(), Duration.ofSeconds(5));

    try (LogCapture logs = LogCapture.of("com.eventhub.notification")) {
      assertThatThrownBy(() -> consumer.handle(broken, 1))
          .isInstanceOf(PoisonMessageException.class);

      assertThat(logs.events()).isNotEmpty();
      assertThat(logs.everything()).doesNotContain(secret);
    }
  }

  @Test
  void should_carry_nothing_of_the_payload_in_the_exception_when_the_json_is_broken() {
    String secret = "SECRET-PAYLOAD-VALUE-4711";
    byte[] broken = ("{\"messageId\": \"" + secret + "\", \"type\": ").getBytes();
    BookingEventsConsumer consumer = consumer(command -> Mono.empty(), Duration.ofSeconds(5));

    assertThatThrownBy(() -> consumer.handle(broken, 1))
        .hasMessageNotContaining(secret)
        .hasNoCause();
  }

  @Test
  void should_log_nothing_of_the_payload_when_a_field_has_a_recognizable_value() {
    UUID user = UUID.randomUUID();
    String secret = "SECRET-AMOUNT-4711";
    String json = BookingEvents.confirmed(UUID.randomUUID(), user).json().replace("150.00", secret);
    BookingEventsConsumer consumer =
        consumer(
            command -> Mono.error(new InvalidValueException("total", "total must be a string")),
            Duration.ofSeconds(5));

    try (LogCapture logs = LogCapture.of("com.eventhub.notification")) {
      assertThatThrownBy(() -> consumer.handle(json.getBytes(), 1))
          .isInstanceOf(InvalidValueException.class);

      assertThat(logs.events()).isNotEmpty();
      assertThat(logs.everything()).doesNotContain(secret).doesNotContain(user.toString());
    }
  }
}
