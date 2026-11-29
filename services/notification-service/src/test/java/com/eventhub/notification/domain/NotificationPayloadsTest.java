package com.eventhub.notification.domain;

import static com.eventhub.notification.domain.NotificationFixtures.BOOKING;
import static com.eventhub.notification.domain.NotificationFixtures.EVENT;
import static com.eventhub.notification.domain.NotificationFixtures.PAYMENT;
import static com.eventhub.notification.domain.NotificationFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A payload as plain data (what is stored as JSON and what the API shows) and back. The field names
 * are the ones of the OpenAPI {@code *Payload} schemas.
 */
class NotificationPayloadsTest {

  private static final Instant WITH_MICROS = Instant.parse("2026-12-01T10:00:00.123456Z");

  @ParameterizedTest
  @MethodSource("onePayloadOfEachType")
  void should_read_back_the_same_payload_when_it_was_written_as_data(NotificationPayload payload) {
    Map<String, Object> data = NotificationPayloads.toData(payload);

    assertThat(NotificationPayloads.fromData(payload.type(), data)).isEqualTo(payload);
  }

  @Test
  void should_write_the_fields_of_the_openapi_schema_when_the_payload_is_confirmed() {
    Map<String, Object> data = NotificationPayloads.toData(confirmed("10.10"));

    assertThat(data.keySet())
        .containsExactly("bookingId", "eventId", "paymentId", "total", "confirmedAt");
    assertThat(data)
        .containsEntry("bookingId", BOOKING.toString())
        .containsEntry("total", Map.of("amount", "10.10", "currency", "PEN"))
        .containsEntry("confirmedAt", "2026-12-01T10:00:00Z");
  }

  @Test
  void should_write_amounts_as_exact_decimal_strings_when_the_payload_has_money() {
    assertThat(NotificationPayloads.toData(confirmed("0.10")).get("total"))
        .isEqualTo(Map.of("amount", "0.10", "currency", "PEN"));
    assertThat(NotificationPayloads.toData(refunded("10.10")).get("amount"))
        .isEqualTo(Map.of("amount", "10.10", "currency", "PEN"));
  }

  @Test
  void should_keep_microseconds_when_an_instant_goes_through_data_and_back() {
    NotificationPayload payload =
        new NotificationPayload.BookingExpired(BOOKING, EVENT, WITH_MICROS);

    NotificationPayload read =
        NotificationPayloads.fromData(payload.type(), NotificationPayloads.toData(payload));

    assertThat(((NotificationPayload.BookingExpired) read).expiredAt()).isEqualTo(WITH_MICROS);
  }

  @Test
  void should_ignore_unknown_fields_when_reading_a_stored_payload() {
    Map<String, Object> data = new HashMap<>(NotificationPayloads.toData(confirmed("150.00")));
    data.put("addedByALaterVersion", "x");

    assertThat(NotificationPayloads.fromData(NotificationType.BOOKING_CONFIRMED, data))
        .isEqualTo(confirmed("150.00"));
  }

  @Test
  void should_fail_naming_the_field_when_a_stored_payload_lacks_one() {
    Map<String, Object> data = new HashMap<>(NotificationPayloads.toData(confirmed("150.00")));
    data.remove("paymentId");

    assertThatThrownBy(
            () -> NotificationPayloads.fromData(NotificationType.BOOKING_CONFIRMED, data))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "paymentId");
  }

  @Test
  void should_not_put_the_user_in_the_data_when_the_payload_is_written() {
    for (NotificationPayload payload : allPayloads()) {
      assertThat(NotificationPayloads.toData(payload)).doesNotContainKey("userId");
    }
  }

  // ---- fixtures ----

  static Stream<Arguments> onePayloadOfEachType() {
    return allPayloads().stream().map(Arguments::of);
  }

  private static List<NotificationPayload> allPayloads() {
    return List.of(
        confirmed("150.00"),
        new NotificationPayload.BookingExpired(BOOKING, EVENT, T0),
        new NotificationPayload.BookingCancelled(BOOKING, EVENT, CancelReason.EVENT_CANCELLED, T0),
        refunded("10.10"));
  }

  private static NotificationPayload.BookingConfirmed confirmed(String amount) {
    return new NotificationPayload.BookingConfirmed(
        BOOKING, EVENT, PAYMENT, Money.of(amount, "PEN"), T0);
  }

  private static NotificationPayload.PaymentRefunded refunded(String amount) {
    return new NotificationPayload.PaymentRefunded(
        BOOKING, EVENT, PAYMENT, Money.of(amount, "PEN"), RefundReason.BOOKING_CANCELLED, T0);
  }
}
