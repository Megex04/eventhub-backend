package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.contracttesting.EventSchemas;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The fixtures every messaging test builds on are valid messages of the real contract. If the
 * schema of booking changes and the fixtures do not, this is the test that says so.
 */
class BookingEventsContractTest {

  static Stream<Arguments> events() {
    return Stream.of(
            BookingEvents.confirmed(),
            BookingEvents.expired(),
            BookingEvents.cancelled(),
            BookingEvents.paymentRefunded(),
            BookingEvents.created())
        .map(event -> Arguments.of(event.type(), event));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_conform_to_the_schema_when_the_fixture_is_built(String type, Event event) {
    assertThat(EventSchemas.violations(type, event.json())).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_report_violations_when_the_user_is_not_a_uuid(String type, Event event) {
    String broken = event.json().replace(event.userId().toString(), "not-a-uuid");

    assertThat(EventSchemas.violations(type, broken)).isNotEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_report_violations_when_the_envelope_names_another_producer(String type, Event event) {
    String broken = event.json().replace("booking-service", "catalog-service");

    assertThat(EventSchemas.violations(type, broken)).isNotEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_carry_the_message_id_given_when_the_fixture_is_built_for_it(
      String type, Event event) {
    UUID id = UUID.randomUUID();

    Event again =
        switch (type) {
          case "BookingConfirmed" -> BookingEvents.confirmed(id, event.userId());
          case "BookingExpired" -> BookingEvents.expired(id, event.userId());
          case "BookingCancelled" -> BookingEvents.cancelled(id, event.userId());
          case "BookingPaymentRefunded" -> BookingEvents.paymentRefunded(id, event.userId());
          default -> BookingEvents.created(id, event.userId());
        };

    assertThat(again.messageId()).isEqualTo(id);
    assertThat(again.json()).contains("\"messageId\": \"" + id + "\"");
  }
}
