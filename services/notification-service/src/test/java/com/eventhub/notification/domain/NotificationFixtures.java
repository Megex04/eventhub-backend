package com.eventhub.notification.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/** Builders for the domain tests: one valid notification of each kind, and clocks. */
final class NotificationFixtures {

  static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
  static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  static final UUID OTHER_USER = UUID.fromString("00000000-0000-4000-8000-0000000000a2");
  static final UUID BOOKING = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
  static final UUID EVENT = UUID.fromString("00000000-0000-4000-8000-0000000000e1");
  static final UUID PAYMENT = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
  static final String MESSAGE_ID = "11111111-1111-4111-8111-111111111111";
  static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  private NotificationFixtures() {}

  static Clock clockAt(Instant instant) {
    return Clock.fixed(instant, ZoneOffset.UTC);
  }

  static NotificationPayload.BookingConfirmed confirmed() {
    return new NotificationPayload.BookingConfirmed(
        BOOKING, EVENT, PAYMENT, Money.of("150.00", "PEN"), T0);
  }

  static NewNotification draft() {
    return NewNotification.of(ID, USER, MESSAGE_ID, confirmed(), T0);
  }

  static Notification unread(long cursor) {
    return draft().persistedWith(cursor);
  }
}
