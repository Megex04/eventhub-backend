package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import com.eventhub.notification.support.LogCapture;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.amqp.core.Message;

/**
 * What the consumer does when a message is not the happy path, on a real RabbitMQ and PostgreSQL:
 * how many attempts the binder makes (the waits are short in the test profile: 200 ms doubling up
 * to 800 ms; the production values are pinned by {@code BookingTopologyConfigTest}), what reaches
 * the dead-letter queue and in what shape, what is acknowledged without a trace, and what is never
 * written to the log or to the headers of the dead letter.
 */
@Timeout(180)
class BookingEventsResilienceIT extends BrokerIT {

  private static final int ATTEMPTS = 5;
  private static final String SECRET = "SECRET-PAYLOAD-VALUE-4711";

  // ---- version it does not read: straight to the dead-letter queue ----

  @Test
  void should_dead_letter_on_the_first_attempt_when_the_major_version_is_unknown() {
    Event event = BookingEvents.confirmed();
    byte[] body = event.json().replace("\"version\": 1", "\"version\": 2").getBytes();

    send(event.routingKey(), body);

    Message dead = receiveDead();
    assertThat(dead.getBody()).isEqualTo(body);
    assertThat(dead.getMessageProperties().getHeaders())
        .containsEntry("x-original-routingKey", event.routingKey());
    assertNothingMoreHappens();
    assertThat(delta(Outcome.POISON)).as("attempts").isEqualTo(1);
    assertThat(deltaDead()).isEqualTo(1);
    assertThat(queued()).isZero();
    assertTheNextValidMessageIsRecorded();
  }

  // ---- unreadable or invalid: every attempt, then the dead-letter queue ----

  static Stream<Arguments> poisonous() {
    Event valid = BookingEvents.confirmed();
    String userId = valid.userId().toString();
    return Stream.of(
        Arguments.of(
            "broken JSON",
            valid.routingKey(),
            ("{\"messageId\": \"" + SECRET + "\", \"type\": ").getBytes(StandardCharsets.UTF_8)),
        Arguments.of(
            "envelope without messageId",
            valid.routingKey(),
            valid
                .json()
                .replace("\"messageId\":", "\"renamed\":")
                .getBytes(StandardCharsets.UTF_8)),
        Arguments.of(
            "required field missing in a known type",
            valid.routingKey(),
            valid
                .json()
                .replace("\"bookingId\":", "\"renamed\":")
                .getBytes(StandardCharsets.UTF_8)),
        Arguments.of(
            "numeric amount",
            valid.routingKey(),
            valid.json().replace("\"150.00\"", "150.00").getBytes(StandardCharsets.UTF_8)),
        Arguments.of(
            "a value that is not valid",
            valid.routingKey(),
            valid.json().replace(userId, SECRET).getBytes(StandardCharsets.UTF_8)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("poisonous")
  void should_retry_every_attempt_and_dead_letter_the_original_when_the_message_is_poison(
      String ignoredName, String routingKey, byte[] body) {
    try (LogCapture logs = LogCapture.of("ROOT")) {
      send(routingKey, body);

      Message dead = receiveDead();
      assertThat(dead.getBody()).as("the body arrives intact").isEqualTo(body);
      assertThat(dead.getMessageProperties().getHeaders())
          .containsEntry("x-original-routingKey", routingKey);
      assertNothingMoreHappens();
      assertThat(delta(Outcome.POISON)).as("attempts").isEqualTo(ATTEMPTS);
      assertThat(deltaDead()).isEqualTo(1);
      assertThat(queued()).as("the main queue is empty").isZero();

      assertThat(logs.everything()).as("logs").doesNotContain(SECRET);
      assertThat(String.valueOf(dead.getMessageProperties().getHeaders()))
          .as("headers of the dead letter")
          .doesNotContain(SECRET);
    }
    assertTheNextValidMessageIsRecorded();
  }

  // ---- what notifies nobody: acknowledged, no trace but the metric ----

  @Test
  void should_acknowledge_without_a_row_or_a_dead_letter_when_the_type_is_unknown() {
    UUID user = UUID.randomUUID();
    Event known = BookingEvents.confirmed(UUID.randomUUID(), user);
    byte[] body = known.json().replace("BookingConfirmed", "BookingSomethingNew").getBytes();

    send(known.routingKey(), body);

    await().atMost(PATIENCE).until(() -> delta(Outcome.IGNORED) == 1);
    assertNothingMoreHappens();
    assertThat(notificationsOf(user)).isEmpty();
    assertThat(delta(Outcome.POISON)).isZero();
    assertThat(delta(Outcome.FAILED)).isZero();
    assertThat(deltaDead()).isZero();
    assertThat(queued()).isZero();
    assertTheNextValidMessageIsRecorded();
  }

  // ---- tolerance ----

  @Test
  void should_record_and_keep_only_what_the_contract_names_when_the_event_has_unknown_fields() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    String json =
        event
            .json()
            .replace("\"producer\"", "\"causationId\": \"" + SECRET + "-ENVELOPE\", \"producer\"")
            .replace("\"bookingId\"", "\"cardNumber\": \"" + SECRET + "-DATA\", \"bookingId\"")
            .replace("\"currency\"", "\"note\": \"" + SECRET + "-NESTED\", \"currency\"");

    send(event.routingKey(), json.getBytes(StandardCharsets.UTF_8));

    await().atMost(PATIENCE).until(() -> delta(Outcome.RECORDED) == 1);
    assertThat(notificationsOf(user)).hasSize(1);
    String stored = storedPayloads(user).getFirst();
    assertThat(stored).contains("bookingId").doesNotContain("SECRET").doesNotContain("cardNumber");
  }

  // ---- successes ----

  @Test
  void should_record_once_and_count_a_duplicate_when_the_same_message_arrives_twice() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);

    send(event.routingKey(), event.body());
    send(event.routingKey(), event.body());

    await().atMost(PATIENCE).until(() -> delta(Outcome.DUPLICATE) == 1);
    assertThat(delta(Outcome.RECORDED)).isEqualTo(1);
    assertThat(notificationsOf(user)).hasSize(1);
    assertThat(deltaDead()).isZero();
  }

  // ---- a use case that fails, recovers or hangs ----

  @Test
  void should_record_on_the_third_attempt_and_not_dead_letter_when_the_failure_is_transient() {
    UUID user = UUID.randomUUID();
    Event event = BookingEvents.confirmed(UUID.randomUUID(), user);
    scripted.failTimes(event.messageId().toString(), 2);

    send(event.routingKey(), event.body());

    await().atMost(PATIENCE).until(() -> delta(Outcome.RECORDED) == 1);
    assertNothingMoreHappens();
    assertThat(scripted.attempts(event.messageId().toString())).isEqualTo(3);
    assertThat(delta(Outcome.FAILED)).isEqualTo(2);
    assertThat(deltaDead()).isZero();
    assertThat(notificationsOf(user)).hasSize(1);
  }

  @Test
  void should_try_five_times_and_dead_letter_when_the_use_case_always_fails() {
    Event event = BookingEvents.confirmed();
    scripted.failAlways(event.messageId().toString());

    send(event.routingKey(), event.body());

    Message dead = receiveDead();
    assertThat(dead.getBody()).isEqualTo(event.body());
    assertNothingMoreHappens();
    assertThat(scripted.attempts(event.messageId().toString())).isEqualTo(ATTEMPTS);
    assertThat(delta(Outcome.FAILED)).isEqualTo(ATTEMPTS);
    assertThat(deltaDead()).isEqualTo(1);
    assertThat(queued()).isZero();
    assertTheNextValidMessageIsRecorded();
  }

  @Test
  void should_try_five_times_and_dead_letter_when_the_use_case_never_answers() {
    Event event = BookingEvents.confirmed();
    scripted.hang(event.messageId().toString());

    send(event.routingKey(), event.body());

    Message dead = receiveDead();
    assertThat(dead.getBody()).isEqualTo(event.body());
    assertNothingMoreHappens();
    assertThat(scripted.attempts(event.messageId().toString())).isEqualTo(ATTEMPTS);
    assertThat(delta(Outcome.FAILED)).isEqualTo(ATTEMPTS);
    assertThat(deltaDead()).isEqualTo(1);
    assertTheNextValidMessageIsRecorded();
  }

  // ---- helpers ----

  private void assertTheNextValidMessageIsRecorded() {
    UUID user = UUID.randomUUID();
    Event next = BookingEvents.expired(UUID.randomUUID(), user);

    send(next.routingKey(), next.body());

    await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsOf(user)).hasSize(1));
  }
}
