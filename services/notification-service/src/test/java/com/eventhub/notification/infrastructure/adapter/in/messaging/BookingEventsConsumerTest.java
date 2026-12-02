package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.infrastructure.config.NotificationProperties;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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
 * The consumer against a fake use case: what it hands over, what it waits for, what it rethrows.
 */
class BookingEventsConsumerTest {

  private static final Duration SMALL_TIMEOUT = Duration.ofMillis(100);

  private static NotificationProperties properties(Duration blockTimeout) {
    return new NotificationProperties(
        new NotificationProperties.Streams(
            5, 500, 1000, Duration.ofSeconds(20), Duration.ofSeconds(15), Duration.ofSeconds(5)),
        new NotificationProperties.Messaging(blockTimeout));
  }

  private static BookingEventsConsumer consumer(
      RecordNotificationUseCase useCase, Duration blockTimeout) {
    return new BookingEventsConsumer(
        JsonMapper.builder().build(), useCase, properties(blockTimeout));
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

    consumer.handle(event.body());

    assertThat(received).hasSize(1);
    assertThat(received.getFirst().messageId()).isEqualTo(event.messageId().toString());
    assertThat(received.getFirst().type()).isEqualTo(type);
    assertThat(received.getFirst().data().get("userId")).isEqualTo(event.userId().toString());
  }

  @Test
  @Timeout(10)
  void should_fail_with_a_timeout_and_cancel_the_work_when_the_use_case_never_emits() {
    AtomicBoolean cancelled = new AtomicBoolean();
    BookingEventsConsumer consumer =
        consumer(
            command -> Mono.<Result>never().doOnCancel(() -> cancelled.set(true)), SMALL_TIMEOUT);

    assertThatThrownBy(() -> consumer.handle(BookingEvents.confirmed().body()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Timeout on blocking read");
    assertThat(cancelled).isTrue();
  }

  @Test
  void should_rethrow_the_failure_when_the_use_case_fails_so_that_the_binder_retries() {
    InvalidValueException failure = new InvalidValueException("userId", "must be a UUID");
    BookingEventsConsumer consumer =
        consumer(command -> Mono.error(failure), Duration.ofSeconds(5));

    assertThatThrownBy(() -> consumer.handle(BookingEvents.confirmed().body())).isSameAs(failure);
  }
}
