package com.eventhub.notification.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * What the notification says, one record per {@link NotificationType}, mirroring the booking event
 * it comes from. JSON is the infrastructure's concern; here it is plain typed data.
 */
public sealed interface NotificationPayload {

  NotificationType type();

  record BookingConfirmed(
      UUID bookingId, UUID eventId, UUID paymentId, Money total, Instant confirmedAt)
      implements NotificationPayload {

    public BookingConfirmed {
      Validation.requiredId("bookingId", bookingId);
      Validation.requiredId("eventId", eventId);
      Validation.requiredId("paymentId", paymentId);
      Validation.required("total", total);
      Validation.required("confirmedAt", confirmedAt);
    }

    @Override
    public NotificationType type() {
      return NotificationType.BOOKING_CONFIRMED;
    }
  }

  record BookingExpired(UUID bookingId, UUID eventId, Instant expiredAt)
      implements NotificationPayload {

    public BookingExpired {
      Validation.requiredId("bookingId", bookingId);
      Validation.requiredId("eventId", eventId);
      Validation.required("expiredAt", expiredAt);
    }

    @Override
    public NotificationType type() {
      return NotificationType.BOOKING_EXPIRED;
    }
  }

  record BookingCancelled(UUID bookingId, UUID eventId, CancelReason reason, Instant cancelledAt)
      implements NotificationPayload {

    public BookingCancelled {
      Validation.requiredId("bookingId", bookingId);
      Validation.requiredId("eventId", eventId);
      Validation.required("reason", reason);
      Validation.required("cancelledAt", cancelledAt);
    }

    @Override
    public NotificationType type() {
      return NotificationType.BOOKING_CANCELLED;
    }
  }

  record PaymentRefunded(
      UUID bookingId,
      UUID eventId,
      UUID paymentId,
      Money amount,
      RefundReason reason,
      Instant refundedAt)
      implements NotificationPayload {

    public PaymentRefunded {
      Validation.requiredId("bookingId", bookingId);
      Validation.requiredId("eventId", eventId);
      Validation.requiredId("paymentId", paymentId);
      Validation.required("amount", amount);
      Validation.required("reason", reason);
      Validation.required("refundedAt", refundedAt);
    }

    @Override
    public NotificationType type() {
      return NotificationType.PAYMENT_REFUNDED;
    }
  }
}
