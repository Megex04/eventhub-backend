package com.eventhub.notification.domain;

/** What happened to the booking; one value per event that notifies the user. */
public enum NotificationType {
  BOOKING_CONFIRMED,
  BOOKING_EXPIRED,
  BOOKING_CANCELLED,
  PAYMENT_REFUNDED
}
