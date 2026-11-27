package com.eventhub.notification.domain;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Reads the fields of an event's {@code data} map, failing with the name of the offending field.
 */
final class EventFields {

  private final Map<String, ?> data;

  EventFields(Map<String, ?> data) {
    this.data = data;
  }

  NotificationPayload confirmed() {
    return new NotificationPayload.BookingConfirmed(
        uuid("bookingId"),
        uuid("eventId"),
        uuid("paymentId"),
        money("total"),
        instant("confirmedAt"));
  }

  NotificationPayload expired() {
    return new NotificationPayload.BookingExpired(
        uuid("bookingId"), uuid("eventId"), instant("expiredAt"));
  }

  NotificationPayload cancelled() {
    return new NotificationPayload.BookingCancelled(
        uuid("bookingId"),
        uuid("eventId"),
        enumValue("reason", CancelReason.class),
        instant("cancelledAt"));
  }

  NotificationPayload refunded() {
    return new NotificationPayload.PaymentRefunded(
        uuid("bookingId"),
        uuid("eventId"),
        uuid("paymentId"),
        money("amount"),
        enumValue("reason", RefundReason.class),
        instant("refundedAt"));
  }

  UUID uuid(String field) {
    String text = text(field);
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      throw new InvalidValueException(field, field + " must be a UUID");
    }
  }

  private Instant instant(String field) {
    try {
      return OffsetDateTime.parse(text(field)).toInstant();
    } catch (DateTimeParseException e) {
      throw new InvalidValueException(field, field + " must be an ISO-8601 date-time with offset");
    }
  }

  private Money money(String field) {
    if (!(required(field) instanceof Map<?, ?> raw)) {
      throw new InvalidValueException(field, field + " must be an object");
    }
    EventFields inner = new EventFields(withStringKeys(raw));
    return Money.of(inner.text("amount"), inner.text("currency"));
  }

  private <E extends Enum<E>> E enumValue(String field, Class<E> type) {
    String text = text(field);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException e) {
      throw new InvalidValueException(field, field + " is not a known value");
    }
  }

  private String text(String field) {
    if (!(required(field) instanceof String text)) {
      throw new InvalidValueException(field, field + " must be a string");
    }
    return text;
  }

  private Object required(String field) {
    Object value = data.get(field);
    if (value == null) {
      throw new InvalidValueException(field, field + " is required");
    }
    return value;
  }

  private static Map<String, Object> withStringKeys(Map<?, ?> raw) {
    Map<String, Object> copy = new HashMap<>();
    raw.forEach((key, value) -> copy.put(String.valueOf(key), value));
    return copy;
  }
}
