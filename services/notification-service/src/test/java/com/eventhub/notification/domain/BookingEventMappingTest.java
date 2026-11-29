package com.eventhub.notification.domain;

import static com.eventhub.notification.domain.NotificationFixtures.BOOKING;
import static com.eventhub.notification.domain.NotificationFixtures.EVENT;
import static com.eventhub.notification.domain.NotificationFixtures.ID;
import static com.eventhub.notification.domain.NotificationFixtures.MESSAGE_ID;
import static com.eventhub.notification.domain.NotificationFixtures.PAYMENT;
import static com.eventhub.notification.domain.NotificationFixtures.T0;
import static com.eventhub.notification.domain.NotificationFixtures.USER;
import static com.eventhub.notification.domain.NotificationFixtures.confirmed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventhub.notification.domain.BookingEventMapping.Outcome;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The event-to-notification mapping is a pure function over plain JDK data (a map, as any JSON
 * reader would produce): the same input always gives the same output, and nothing is read from the
 * environment.
 */
class BookingEventMappingTest {

  private static final String AT = "2026-12-01T10:00:00Z";

  // ---- the four events that do produce a notification ----

  @Test
  void should_map_to_a_notification_for_the_user_when_a_confirmation_arrives() {
    Outcome outcome = map("BookingConfirmed", confirmedData());

    assertThat(outcome).isInstanceOf(Outcome.Mapped.class);
    NewNotification draft = ((Outcome.Mapped) outcome).draft();
    assertThat(draft.id()).isEqualTo(ID);
    assertThat(draft.userId()).isEqualTo(USER);
    assertThat(draft.sourceMessageId()).isEqualTo(MESSAGE_ID);
    assertThat(draft.type()).isEqualTo(NotificationType.BOOKING_CONFIRMED);
    assertThat(draft.payload())
        .isEqualTo(
            new NotificationPayload.BookingConfirmed(
                BOOKING, EVENT, PAYMENT, Money.of("150.00", "PEN"), T0));
    assertThat(draft.createdAt()).isEqualTo(T0.plusSeconds(5));
  }

  @Test
  void should_map_to_booking_expired_when_an_expiration_arrives() {
    NewNotification draft =
        mapped(
            "BookingExpired",
            Map.of(
                "bookingId", BOOKING.toString(),
                "userId", USER.toString(),
                "eventId", EVENT.toString(),
                "expiredAt", AT));

    assertThat(draft.type()).isEqualTo(NotificationType.BOOKING_EXPIRED);
    assertThat(draft.payload())
        .isEqualTo(new NotificationPayload.BookingExpired(BOOKING, EVENT, T0));
  }

  @ParameterizedTest
  @ValueSource(strings = {"USER_REQUEST", "EVENT_CANCELLED"})
  void should_map_to_booking_cancelled_with_its_reason_when_a_cancellation_arrives(String reason) {
    NewNotification draft =
        mapped(
            "BookingCancelled",
            Map.of(
                "bookingId", BOOKING.toString(),
                "userId", USER.toString(),
                "eventId", EVENT.toString(),
                "reason", reason,
                "cancelledAt", AT));

    assertThat(draft.type()).isEqualTo(NotificationType.BOOKING_CANCELLED);
    assertThat(draft.payload())
        .isEqualTo(
            new NotificationPayload.BookingCancelled(
                BOOKING, EVENT, CancelReason.valueOf(reason), T0));
  }

  @ParameterizedTest
  @ValueSource(strings = {"BOOKING_EXPIRED_DURING_PAYMENT", "BOOKING_CANCELLED", "EVENT_CANCELLED"})
  void should_map_to_payment_refunded_with_its_reason_when_a_refund_arrives(String reason) {
    NewNotification draft = mapped("BookingPaymentRefunded", refundedData(reason));

    assertThat(draft.type()).isEqualTo(NotificationType.PAYMENT_REFUNDED);
    assertThat(draft.payload())
        .isEqualTo(
            new NotificationPayload.PaymentRefunded(
                BOOKING,
                EVENT,
                PAYMENT,
                Money.of("150.00", "PEN"),
                RefundReason.valueOf(reason),
                T0));
  }

  // ---- what produces no notification: reported, never an error ----

  @Test
  void should_ignore_the_event_when_it_is_booking_created() {
    Outcome outcome = map("BookingCreated", Map.of("bookingId", BOOKING.toString()));

    assertThat(outcome)
        .isEqualTo(new Outcome.Ignored("BookingCreated", Outcome.Reason.NO_NOTIFICATION_FOR_TYPE));
  }

  @Test
  void should_discard_and_name_the_type_when_it_is_unknown() {
    Outcome outcome = map("SomethingNew", Map.of("anything", "at all"));

    assertThat(outcome).isEqualTo(new Outcome.Ignored("SomethingNew", Outcome.Reason.UNKNOWN_TYPE));
  }

  @Test
  void should_discard_an_unknown_type_even_when_its_data_is_missing() {
    assertThat(BookingEventMapping.map(ID, MESSAGE_ID, "SomethingNew", null, T0))
        .isEqualTo(new Outcome.Ignored("SomethingNew", Outcome.Reason.UNKNOWN_TYPE));
  }

  @Test
  void should_not_read_the_data_when_the_event_does_not_notify() {
    assertThat(BookingEventMapping.map(ID, MESSAGE_ID, "BookingCreated", null, T0))
        .isInstanceOf(Outcome.Ignored.class);
  }

  @Test
  void should_discard_the_type_when_it_differs_only_in_case() {
    assertThat(map("bookingconfirmed", confirmedData()))
        .isEqualTo(new Outcome.Ignored("bookingconfirmed", Outcome.Reason.UNKNOWN_TYPE));
  }

  // ---- tolerant reader: takes what it needs, ignores the rest ----

  @Test
  void should_ignore_unknown_fields_when_the_data_has_extra_ones() {
    Map<String, Object> data = confirmedData();
    data.put("somethingAddedInTheFuture", "x");
    data.put("nested", Map.of("a", 1));

    NewNotification draft = mapped("BookingConfirmed", data);

    assertThat(draft.payload()).isEqualTo(confirmed());
  }

  @Test
  void should_ignore_unknown_fields_when_money_has_extra_ones() {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", "150.00", "currency", "PEN", "formatted", "S/ 150.00"));

    assertThat(mapped("BookingConfirmed", data).payload()).isEqualTo(confirmed());
  }

  @Test
  void should_read_the_same_instant_when_it_is_written_with_an_offset() {
    Map<String, Object> data = confirmedData();
    data.put("confirmedAt", "2026-12-01T05:00:00-05:00");

    assertThat(
            ((NotificationPayload.BookingConfirmed) mapped("BookingConfirmed", data).payload())
                .confirmedAt())
        .isEqualTo(T0);
  }

  @Test
  void should_read_money_with_two_decimals_when_the_amount_has_another_scale() {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", "150", "currency", "PEN"));

    assertThat(
            ((NotificationPayload.BookingConfirmed) mapped("BookingConfirmed", data).payload())
                .total())
        .isEqualTo(Money.of("150.00", "PEN"));
  }

  // ---- amounts travel as decimal strings: no float ever touches them ----

  @ParameterizedTest
  @CsvSource({"10.10,10.10", "0.10,0.10", "0.1,0.10", "1234567.80,1234567.80", "0.01,0.01"})
  void should_keep_the_decimal_text_of_an_amount_exactly_when_it_reaches_the_payload(
      String sent, String expected) {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", sent, "currency", "PEN"));

    NotificationPayload.BookingConfirmed payload =
        (NotificationPayload.BookingConfirmed) mapped("BookingConfirmed", data).payload();

    assertThat(payload.total().amount().toPlainString()).isEqualTo(expected);
  }

  @Test
  void should_keep_the_refunded_amount_exact_when_it_is_a_decimal_string() {
    Map<String, Object> data = refundedData("BOOKING_CANCELLED");
    data.put("amount", Map.of("amount", "10.10", "currency", "PEN"));

    NotificationPayload.PaymentRefunded payload =
        (NotificationPayload.PaymentRefunded) mapped("BookingPaymentRefunded", data).payload();

    assertThat(payload.amount().amount().toPlainString()).isEqualTo("10.10");
  }

  @ParameterizedTest
  @ValueSource(doubles = {10.1, 0.1, 150.0})
  void should_reject_the_amount_when_it_arrives_as_a_number(double sent) {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", sent, "currency", "PEN"));

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "amount");
  }

  // ---- only a whitelist of fields per type is copied, never the whole data ----

  @ParameterizedTest
  @MethodSource("payloadFieldsPerType")
  void should_copy_only_the_whitelisted_fields_when_the_data_carries_more(
      String type, List<String> expectedComponents) {
    Map<String, Object> data = dataFor(type);
    data.put("email", "someone@example.com");
    data.put("cardToken", "tok_secret");
    data.put("internalNote", "do not forward");

    NotificationPayload payload = mapped(type, data).payload();

    assertThat(
            java.util.Arrays.stream(payload.getClass().getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName))
        .containsExactlyInAnyOrderElementsOf(expectedComponents);
    assertThat(payload.toString()).doesNotContain("someone@example.com", "tok_secret", "do not");
  }

  @Test
  void should_not_put_the_user_id_inside_the_payload_when_the_event_carries_it() {
    for (String type :
        List.of(
            "BookingConfirmed", "BookingExpired", "BookingCancelled", "BookingPaymentRefunded")) {
      NotificationPayload payload = mapped(type, dataFor(type)).payload();

      assertThat(payload.toString()).doesNotContain(USER.toString());
    }
  }

  // ---- ... and fails, naming the field, when something it needs is missing or malformed ----

  @ParameterizedTest
  @MethodSource("requiredFieldsPerType")
  void should_fail_naming_the_field_when_a_required_field_is_missing(String type, String field) {
    Map<String, Object> data = dataFor(type);
    data.remove(field);

    assertThatThrownBy(() -> map(type, data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", field);
  }

  @ParameterizedTest
  @MethodSource("requiredFieldsPerType")
  void should_fail_naming_the_field_when_a_required_field_is_null(String type, String field) {
    Map<String, Object> data = dataFor(type);
    data.put(field, null);

    assertThatThrownBy(() -> map(type, data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", field);
  }

  @ParameterizedTest
  @ValueSource(strings = {"not-a-uuid", "", "1234", "00000000-0000-4000-8000"})
  void should_fail_when_an_id_is_not_a_uuid(String bad) {
    Map<String, Object> data = confirmedData();
    data.put("userId", bad);

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "userId");
  }

  @Test
  void should_fail_when_an_id_is_not_a_string() {
    Map<String, Object> data = confirmedData();
    data.put("bookingId", 12345);

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "bookingId");
  }

  @ParameterizedTest
  @ValueSource(strings = {"yesterday", "2026-12-01", "2026-12-01T10:00:00", ""})
  void should_fail_when_a_timestamp_is_not_an_iso_instant(String bad) {
    Map<String, Object> data = confirmedData();
    data.put("confirmedAt", bad);

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "confirmedAt");
  }

  @Test
  void should_fail_when_money_is_not_an_object() {
    Map<String, Object> data = confirmedData();
    data.put("total", "150.00 PEN");

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "total");
  }

  @Test
  void should_fail_naming_the_inner_field_when_money_lacks_its_currency() {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", "150.00"));

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "currency");
  }

  @Test
  void should_fail_when_the_amount_is_malformed() {
    Map<String, Object> data = confirmedData();
    data.put("total", Map.of("amount", "lots", "currency", "PEN"));

    assertThatThrownBy(() -> map("BookingConfirmed", data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "amount");
  }

  @Test
  void should_fail_when_a_reason_is_not_one_the_contract_lists() {
    assertThatThrownBy(() -> mapped("BookingPaymentRefunded", refundedData("BECAUSE")))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "reason");
  }

  @Test
  void should_fail_when_the_data_is_missing_for_a_type_that_notifies() {
    assertThatThrownBy(() -> BookingEventMapping.map(ID, MESSAGE_ID, "BookingConfirmed", null, T0))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "data");
  }

  @Test
  void should_fail_when_the_message_id_is_missing_because_idempotency_depends_on_it() {
    assertThatThrownBy(
            () -> BookingEventMapping.map(ID, null, "BookingConfirmed", confirmedData(), T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(
            () -> BookingEventMapping.map(ID, "  ", "BookingConfirmed", confirmedData(), T0))
        .isInstanceOf(InvalidValueException.class);
  }

  @Test
  void should_fail_when_the_type_is_missing() {
    assertThatThrownBy(() -> BookingEventMapping.map(ID, MESSAGE_ID, null, confirmedData(), T0))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "type");
  }

  // ---- purity ----

  @Test
  void should_give_the_same_result_when_the_same_input_is_mapped_twice() {
    assertThat(map("BookingConfirmed", confirmedData()))
        .isEqualTo(map("BookingConfirmed", confirmedData()));
  }

  @Test
  void should_not_modify_the_data_when_it_maps_it() {
    Map<String, Object> data = confirmedData();
    Map<String, Object> copy = new HashMap<>(data);

    map("BookingConfirmed", data);

    assertThat(data).isEqualTo(copy);
  }

  // ---- fixtures ----

  private static Outcome map(String type, Map<String, ?> data) {
    return BookingEventMapping.map(ID, MESSAGE_ID, type, data, T0.plusSeconds(5));
  }

  private static NewNotification mapped(String type, Map<String, ?> data) {
    Outcome outcome = map(type, data);
    assertThat(outcome).isInstanceOf(Outcome.Mapped.class);
    return ((Outcome.Mapped) outcome).draft();
  }

  private static Map<String, Object> confirmedData() {
    Map<String, Object> data = new HashMap<>();
    data.put("bookingId", BOOKING.toString());
    data.put("userId", USER.toString());
    data.put("eventId", EVENT.toString());
    data.put("paymentId", PAYMENT.toString());
    data.put("total", Map.of("amount", "150.00", "currency", "PEN"));
    data.put("confirmedAt", AT);
    return data;
  }

  private static Map<String, Object> refundedData(String reason) {
    Map<String, Object> data = new HashMap<>();
    data.put("bookingId", BOOKING.toString());
    data.put("userId", USER.toString());
    data.put("eventId", EVENT.toString());
    data.put("paymentId", PAYMENT.toString());
    data.put("amount", Map.of("amount", "150.00", "currency", "PEN"));
    data.put("reason", reason);
    data.put("refundedAt", AT);
    return data;
  }

  private static Map<String, Object> dataFor(String type) {
    Map<String, Object> data =
        switch (type) {
          case "BookingConfirmed" -> confirmedData();
          case "BookingPaymentRefunded" -> refundedData("BOOKING_CANCELLED");
          case "BookingExpired" ->
              new HashMap<>(
                  Map.of(
                      "bookingId", BOOKING.toString(),
                      "userId", USER.toString(),
                      "eventId", EVENT.toString(),
                      "expiredAt", AT));
          case "BookingCancelled" ->
              new HashMap<>(
                  Map.of(
                      "bookingId", BOOKING.toString(),
                      "userId", USER.toString(),
                      "eventId", EVENT.toString(),
                      "reason", "USER_REQUEST",
                      "cancelledAt", AT));
          default -> throw new IllegalArgumentException(type);
        };
    return data;
  }

  /** The fields each payload exposes: the ones of the OpenAPI {@code *Payload} schemas. */
  static Stream<Arguments> payloadFieldsPerType() {
    return Stream.of(
        Arguments.of(
            "BookingConfirmed",
            List.of("bookingId", "eventId", "paymentId", "total", "confirmedAt")),
        Arguments.of("BookingExpired", List.of("bookingId", "eventId", "expiredAt")),
        Arguments.of("BookingCancelled", List.of("bookingId", "eventId", "reason", "cancelledAt")),
        Arguments.of(
            "BookingPaymentRefunded",
            List.of("bookingId", "eventId", "paymentId", "amount", "reason", "refundedAt")));
  }

  /**
   * Every required field of every notifying event, as the JSON Schemas of contracts/events list.
   */
  static Stream<Arguments> requiredFieldsPerType() {
    Map<String, List<String>> required =
        Map.of(
            "BookingConfirmed",
            List.of("bookingId", "userId", "eventId", "paymentId", "total", "confirmedAt"),
            "BookingExpired",
            List.of("bookingId", "userId", "eventId", "expiredAt"),
            "BookingCancelled",
            List.of("bookingId", "userId", "eventId", "reason", "cancelledAt"),
            "BookingPaymentRefunded",
            List.of(
                "bookingId", "userId", "eventId", "paymentId", "amount", "reason", "refundedAt"));
    return required.entrySet().stream()
        .flatMap(e -> e.getValue().stream().map(field -> Arguments.of(e.getKey(), field)));
  }
}
