package com.eventhub.notification.domain;

/** Why a booking was cancelled (mirrors the {@code BookingCancelled} event). */
public enum CancelReason {
  USER_REQUEST,
  EVENT_CANCELLED
}
