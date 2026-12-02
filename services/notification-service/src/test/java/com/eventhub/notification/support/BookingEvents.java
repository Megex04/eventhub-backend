package com.eventhub.notification.support;

import java.util.UUID;

/**
 * Booking events as booking publishes them: the envelope v1 around the {@code data} of each type,
 * with the routing key the contract gives it. {@code BookingEventsContractTest} validates every one
 * against the real schemas of {@code contracts/events}, so a fixture that drifts from the contract
 * fails there instead of silently testing something booking would never send.
 */
public final class BookingEvents {

  /** One message: what is published, with the routing key it travels under. */
  public record Event(String type, String routingKey, UUID messageId, UUID userId, String json) {

    public byte[] body() {
      return json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  private static final String OCCURRED_AT = "2026-12-01T10:00:00Z";

  private BookingEvents() {}

  public static Event confirmed(UUID messageId, UUID userId) {
    return event(
        "BookingConfirmed",
        "booking.booking.confirmed.v1",
        messageId,
        userId,
        """
        "paymentId": "%s",
        "total": {"amount": "150.00", "currency": "PEN"},
        "confirmedAt": "%s"
        """
            .formatted(UUID.randomUUID(), OCCURRED_AT));
  }

  public static Event expired(UUID messageId, UUID userId) {
    return event(
        "BookingExpired",
        "booking.booking.expired.v1",
        messageId,
        userId,
        """
        "expiredAt": "%s"
        """
            .formatted(OCCURRED_AT));
  }

  public static Event cancelled(UUID messageId, UUID userId) {
    return event(
        "BookingCancelled",
        "booking.booking.cancelled.v1",
        messageId,
        userId,
        """
        "reason": "USER_REQUEST",
        "cancelledAt": "%s"
        """
            .formatted(OCCURRED_AT));
  }

  public static Event paymentRefunded(UUID messageId, UUID userId) {
    return event(
        "BookingPaymentRefunded",
        "booking.booking.payment-refunded.v1",
        messageId,
        userId,
        """
        "paymentId": "%s",
        "amount": {"amount": "150.00", "currency": "PEN"},
        "reason": "BOOKING_CANCELLED",
        "refundedAt": "%s"
        """
            .formatted(UUID.randomUUID(), OCCURRED_AT));
  }

  /** Booking emits it, but no queue of this service is bound to it: it never notifies. */
  public static Event created(UUID messageId, UUID userId) {
    return event(
        "BookingCreated",
        "booking.booking.created.v1",
        messageId,
        userId,
        """
        "items": [{"zoneId": "%s", "quantity": 2, "unitPrice": {"amount": "75.00", "currency": "PEN"}}],
        "total": {"amount": "150.00", "currency": "PEN"},
        "expiresAt": "2026-12-01T10:10:00Z"
        """
            .formatted(UUID.randomUUID()));
  }

  public static Event confirmed() {
    return confirmed(UUID.randomUUID(), UUID.randomUUID());
  }

  public static Event expired() {
    return expired(UUID.randomUUID(), UUID.randomUUID());
  }

  public static Event cancelled() {
    return cancelled(UUID.randomUUID(), UUID.randomUUID());
  }

  public static Event paymentRefunded() {
    return paymentRefunded(UUID.randomUUID(), UUID.randomUUID());
  }

  public static Event created() {
    return created(UUID.randomUUID(), UUID.randomUUID());
  }

  private static Event event(
      String type, String routingKey, UUID messageId, UUID userId, String specificFields) {
    String json =
        """
        {
          "messageId": "%s",
          "type": "%s",
          "version": 1,
          "occurredAt": "%s",
          "correlationId": "%s",
          "producer": "booking-service",
          "data": {
            "bookingId": "%s",
            "userId": "%s",
            "eventId": "%s",
            %s
          }
        }
        """
            .formatted(
                messageId,
                type,
                OCCURRED_AT,
                UUID.randomUUID(),
                UUID.randomUUID(),
                userId,
                UUID.randomUUID(),
                specificFields.strip());
    return new Event(type, routingKey, messageId, userId, json);
  }
}
