package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.support.BookingEvents;
import com.eventhub.notification.support.BookingEvents.Event;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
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

  // ---- tolerance and what is rejected ----

  private static String withEnvelope(String json, String from, String to) {
    assertThat(json).contains(from);
    return json.replace(from, to);
  }

  @Test
  void should_ignore_unknown_fields_when_the_envelope_and_the_data_carry_them() {
    Event event = BookingEvents.confirmed();
    String json =
        withEnvelope(
            event.json(), "\"producer\"", "\"causationId\": \"x\", \"extra\": [1], \"producer\"");
    json = withEnvelope(json, "\"bookingId\"", "\"newField\": {\"a\": 1}, \"bookingId\"");

    Command command = reader.read(json.getBytes());

    assertThat(command.messageId()).isEqualTo(event.messageId().toString());
    assertThat(command.data()).containsKey("newField");
  }

  @Test
  void should_reject_a_major_version_it_does_not_read_when_the_envelope_is_otherwise_valid() {
    String json =
        withEnvelope(BookingEvents.confirmed().json(), "\"version\": 1", "\"version\": 2");

    assertThatThrownBy(() -> reader.read(json.getBytes()))
        .isInstanceOf(UnsupportedVersionException.class)
        .hasMessageContaining("version 2");
  }

  @Test
  void should_reject_a_major_version_before_looking_at_the_data_when_version_2_changes_it() {
    String json =
        "{\"messageId\": \"m\", \"type\": \"BookingConfirmed\", \"version\": 2, \"data\": \"other shape\"}";

    assertThatThrownBy(() -> reader.read(json.getBytes()))
        .isInstanceOf(UnsupportedVersionException.class);
  }

  @ParameterizedTest(name = "{0}")
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"\"messageId\"", "\"type\"", "\"version\"", "\"data\""})
  void should_reject_the_message_as_poison_when_an_envelope_field_is_missing(String field) {
    String json = BookingEvents.confirmed().json().replace(field + ":", "\"renamed\":");

    assertThatThrownBy(() -> reader.read(json.getBytes()))
        .isInstanceOf(PoisonMessageException.class);
  }

  @Test
  void should_reject_the_message_as_poison_when_the_version_is_below_one() {
    String json =
        withEnvelope(BookingEvents.confirmed().json(), "\"version\": 1", "\"version\": 0");

    assertThatThrownBy(() -> reader.read(json.getBytes()))
        .isInstanceOf(PoisonMessageException.class);
  }

  @Test
  void should_reject_the_message_as_poison_when_the_body_is_not_an_object() {
    assertThatThrownBy(() -> reader.read("[1, 2]".getBytes()))
        .isInstanceOf(PoisonMessageException.class);
  }

  @Test
  void should_hand_an_unknown_type_over_when_the_envelope_is_valid() {
    String json =
        withEnvelope(BookingEvents.confirmed().json(), "BookingConfirmed", "BookingSomethingNew");

    assertThat(reader.read(json.getBytes()).type()).isEqualTo("BookingSomethingNew");
  }

  @Test
  void should_keep_a_numeric_amount_numeric_when_the_mapping_has_to_reject_it() {
    String json = withEnvelope(BookingEvents.confirmed().json(), "\"150.00\"", "150.00");

    Command command = reader.read(json.getBytes());

    assertThat(((Map<?, ?>) command.data().get("total")).get("amount"))
        .isNotInstanceOf(String.class);
  }
}
