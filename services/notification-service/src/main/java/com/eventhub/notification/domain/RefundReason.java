package com.eventhub.notification.domain;

/** Why a payment was refunded (mirrors the {@code BookingPaymentRefunded} event). */
public enum RefundReason {
  BOOKING_EXPIRED_DURING_PAYMENT,
  BOOKING_CANCELLED,
  EVENT_CANCELLED
}
