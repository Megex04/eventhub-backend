package com.eventhub.notification.support;

import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;

/** Fills the table in one statement, for tests that need hundreds or thousands of rows. */
public final class NotificationSeed {

  private NotificationSeed() {}

  /** {@code count} unread BookingExpired notifications for the user, cursors in insertion order. */
  public static void seed(DatabaseClient client, UUID userId, int count) {
    client
        .sql(
            "INSERT INTO notification (id, user_id, type, payload, source_message_id, created_at)"
                + " SELECT gen_random_uuid(), $1, 'BOOKING_EXPIRED',"
                + " jsonb_build_object('bookingId', gen_random_uuid()::text,"
                + " 'eventId', gen_random_uuid()::text, 'expiredAt', '2026-12-01T10:00:00Z'),"
                + " 'm-' || n, now() FROM generate_series(1, $2) AS n")
        .bind(0, userId)
        .bind(1, count)
        .fetch()
        .rowsUpdated()
        .block();
  }
}
