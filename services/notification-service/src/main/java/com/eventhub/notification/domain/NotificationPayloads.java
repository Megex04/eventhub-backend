package com.eventhub.notification.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A payload as plain JDK data and back: what the infrastructure stores as JSON and what the API
 * shows. The field names are those of the OpenAPI {@code *Payload} schemas and of the booking
 * events, amounts are decimal strings and instants ISO-8601, so no number ever turns an amount into
 * a float. Reading is tolerant (unknown fields are ignored) like the event mapping, because it
 * shares its reader.
 */
public final class NotificationPayloads {

  private NotificationPayloads() {}

  public static Map<String, Object> toData(NotificationPayload payload) {
    Map<String, Object> data = new LinkedHashMap<>();
    switch (payload) {
      case NotificationPayload.BookingConfirmed p -> {
        data.put("bookingId", p.bookingId().toString());
        data.put("eventId", p.eventId().toString());
        data.put("paymentId", p.paymentId().toString());
        data.put("total", money(p.total()));
        data.put("confirmedAt", p.confirmedAt().toString());
      }
      case NotificationPayload.BookingExpired p -> {
        data.put("bookingId", p.bookingId().toString());
        data.put("eventId", p.eventId().toString());
        data.put("expiredAt", p.expiredAt().toString());
      }
      case NotificationPayload.BookingCancelled p -> {
        data.put("bookingId", p.bookingId().toString());
        data.put("eventId", p.eventId().toString());
        data.put("reason", p.reason().name());
        data.put("cancelledAt", p.cancelledAt().toString());
      }
      case NotificationPayload.PaymentRefunded p -> {
        data.put("bookingId", p.bookingId().toString());
        data.put("eventId", p.eventId().toString());
        data.put("paymentId", p.paymentId().toString());
        data.put("amount", money(p.amount()));
        data.put("reason", p.reason().name());
        data.put("refundedAt", p.refundedAt().toString());
      }
    }
    return data;
  }

  /**
   * @throws InvalidValueException naming the field when one is missing or malformed
   */
  public static NotificationPayload fromData(NotificationType type, Map<String, ?> data) {
    EventFields fields = new EventFields(Validation.required("data", data));
    return switch (type) {
      case BOOKING_CONFIRMED -> fields.confirmed();
      case BOOKING_EXPIRED -> fields.expired();
      case BOOKING_CANCELLED -> fields.cancelled();
      case PAYMENT_REFUNDED -> fields.refunded();
    };
  }

  private static Map<String, Object> money(Money money) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("amount", money.amount().toPlainString());
    data.put("currency", money.currency());
    return data;
  }
}
