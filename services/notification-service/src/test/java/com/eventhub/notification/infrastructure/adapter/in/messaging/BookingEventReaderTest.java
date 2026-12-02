package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/** The happy path of the reader, for the four types that notify and the one that does not. */
class BookingEventReaderTest {

  private final BookingEventReader reader = new BookingEventReader(JsonMapper.builder().build());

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
  void should_take_the_message_id_and_the_type_from_the_envelope_when_the_event_is_valid(
      String type, Event event) {
    Command command = reader.read(event.body());

    assertThat(command.messageId()).isEqualTo(event.messageId().toString());
    assertThat(command.type()).isEqualTo(type);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_hand_over_the_ids_of_the_data_when_the_event_is_valid(String type, Event event) {
    Command command = reader.read(event.body());

    assertThat(command.data().get("userId")).isEqualTo(event.userId().toString());
    assertThat(command.data()).containsKeys("bookingId", "eventId");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_hand_over_plain_jdk_values_when_the_event_is_valid(String type, Event event) {
    Command command = reader.read(event.body());

    assertThat(command.data().values())
        .allSatisfy(value -> assertThat(value.getClass().getName()).startsWith("java."));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("events")
  void should_keep_an_amount_as_a_map_of_strings_when_the_type_carries_one(
      String type, Event event) {
    Command command = reader.read(event.body());

    Object amount =
        type.equals("BookingPaymentRefunded")
            ? command.data().get("amount")
            : command.data().get("total");

    if (type.equals("BookingExpired") || type.equals("BookingCancelled")) {
      assertThat(amount).isNull();
    } else {
      assertThat(amount).isEqualTo(Map.of("amount", "150.00", "currency", "PEN"));
    }
  }
}
