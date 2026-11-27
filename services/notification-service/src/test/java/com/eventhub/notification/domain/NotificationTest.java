package com.eventhub.notification.domain;

import static com.eventhub.notification.domain.NotificationFixtures.ID;
import static com.eventhub.notification.domain.NotificationFixtures.MESSAGE_ID;
import static com.eventhub.notification.domain.NotificationFixtures.OTHER_USER;
import static com.eventhub.notification.domain.NotificationFixtures.T0;
import static com.eventhub.notification.domain.NotificationFixtures.USER;
import static com.eventhub.notification.domain.NotificationFixtures.clockAt;
import static com.eventhub.notification.domain.NotificationFixtures.confirmed;
import static com.eventhub.notification.domain.NotificationFixtures.draft;
import static com.eventhub.notification.domain.NotificationFixtures.unread;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationTest {

  // ---- two forms: a draft has no cursor, a persisted notification always has one ----

  @Test
  void should_become_a_notification_with_the_cursor_the_database_assigned_when_persisted() {
    Notification persisted = draft().persistedWith(42L);

    assertThat(persisted.id()).isEqualTo(ID);
    assertThat(persisted.cursor()).isEqualTo(42L);
    assertThat(persisted.userId()).isEqualTo(USER);
    assertThat(persisted.type()).isEqualTo(NotificationType.BOOKING_CONFIRMED);
    assertThat(persisted.payload()).isEqualTo(confirmed());
    assertThat(persisted.createdAt()).isEqualTo(T0);
    assertThat(persisted.readAt()).isEmpty();
    assertThat(persisted.isRead()).isFalse();
  }

  @Test
  void should_keep_the_source_message_id_on_the_draft_for_idempotent_insertion() {
    assertThat(draft().sourceMessageId()).isEqualTo(MESSAGE_ID);
  }

  @Test
  void should_take_the_type_from_the_payload_so_both_can_never_disagree() {
    NotificationPayload expired =
        new NotificationPayload.BookingExpired(
            NotificationFixtures.BOOKING, NotificationFixtures.EVENT, T0);

    assertThat(NewNotification.of(ID, USER, MESSAGE_ID, expired, T0).type())
        .isEqualTo(NotificationType.BOOKING_EXPIRED);
  }

  @Test
  void should_reject_a_cursor_that_is_not_positive_because_identity_starts_at_one() {
    assertThatThrownBy(() -> draft().persistedWith(0L))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "cursor");
    assertThatThrownBy(() -> draft().persistedWith(-5L)).isInstanceOf(InvalidValueException.class);
  }

  @Test
  void should_reject_a_draft_with_a_missing_part() {
    assertThatThrownBy(() -> NewNotification.of(null, USER, MESSAGE_ID, confirmed(), T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(() -> NewNotification.of(ID, null, MESSAGE_ID, confirmed(), T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(() -> NewNotification.of(ID, USER, null, confirmed(), T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(() -> NewNotification.of(ID, USER, " ", confirmed(), T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(() -> NewNotification.of(ID, USER, MESSAGE_ID, null, T0))
        .isInstanceOf(InvalidValueException.class);
    assertThatThrownBy(() -> NewNotification.of(ID, USER, MESSAGE_ID, confirmed(), null))
        .isInstanceOf(InvalidValueException.class);
  }

  @Test
  void should_truncate_created_at_to_microseconds_because_that_is_what_the_database_keeps() {
    Instant withNanos = Instant.parse("2026-12-01T10:00:00.123456789Z");

    NewNotification draft = NewNotification.of(ID, USER, MESSAGE_ID, confirmed(), withNanos);

    assertThat(draft.createdAt()).isEqualTo(Instant.parse("2026-12-01T10:00:00.123456Z"));
  }

  // ---- restore (what the persistence adapter reads back) ----

  @Test
  void should_restore_an_already_read_notification() {
    Instant readAt = T0.plusSeconds(60);

    Notification restored = Notification.restore(ID, 7L, USER, confirmed(), T0, readAt);

    assertThat(restored.isRead()).isTrue();
    assertThat(restored.readAt()).contains(readAt);
  }

  @Test
  void should_restore_an_unread_notification_when_read_at_is_absent() {
    Notification restored = Notification.restore(ID, 7L, USER, confirmed(), T0, null);

    assertThat(restored.isRead()).isFalse();
    assertThat(restored.readAt()).isEmpty();
  }

  // ---- markRead ----

  @Test
  void should_record_the_clock_time_when_marked_read() {
    Notification notification = unread(1L);

    boolean changed = notification.markRead(clockAt(T0.plusSeconds(30)));

    assertThat(changed).isTrue();
    assertThat(notification.readAt()).contains(T0.plusSeconds(30));
    assertThat(notification.isRead()).isTrue();
  }

  @Test
  void should_keep_the_original_read_at_when_marked_read_a_second_time() {
    Notification notification = unread(1L);
    notification.markRead(clockAt(T0.plusSeconds(30)));

    boolean changed = notification.markRead(clockAt(T0.plusSeconds(999)));

    assertThat(changed).isFalse();
    assertThat(notification.readAt()).contains(T0.plusSeconds(30));
  }

  @Test
  void should_keep_the_original_read_at_when_many_calls_follow_each_other() {
    Notification notification = unread(1L);
    notification.markRead(clockAt(T0.plusSeconds(1)));

    for (int i = 2; i < 20; i++) {
      notification.markRead(clockAt(T0.plusSeconds(i)));
    }

    assertThat(notification.readAt()).contains(T0.plusSeconds(1));
  }

  @Test
  void should_not_change_a_restored_read_notification_when_marked_read_again() {
    Instant original = T0.plusSeconds(5);
    Notification restored = Notification.restore(ID, 7L, USER, confirmed(), T0, original);

    boolean changed = restored.markRead(clockAt(T0.plusSeconds(500)));

    assertThat(changed).isFalse();
    assertThat(restored.readAt()).contains(original);
  }

  @Test
  void should_truncate_read_at_to_microseconds_because_that_is_what_the_database_keeps() {
    Notification notification = unread(1L);
    Instant withNanos = T0.plusSeconds(1).plusNanos(123_456_789);

    notification.markRead(clockAt(withNanos));

    assertThat(notification.readAt().orElseThrow())
        .isEqualTo(withNanos.truncatedTo(ChronoUnit.MICROS))
        .isEqualTo(Instant.parse("2026-12-01T10:00:01.123456Z"));
  }

  @Test
  void should_accept_a_clock_that_reads_exactly_the_creation_instant() {
    Notification notification = unread(1L);

    assertThat(notification.markRead(clockAt(T0))).isTrue();
    assertThat(notification.readAt()).contains(T0);
  }

  // ---- ownership: somebody else's notification looks exactly like a missing one ----

  @Test
  void should_mark_read_when_the_requester_is_the_owner() {
    Notification notification = unread(1L);

    boolean changed = notification.markReadBy(USER, clockAt(T0.plusSeconds(3)));

    assertThat(changed).isTrue();
    assertThat(notification.readAt()).contains(T0.plusSeconds(3));
  }

  @Test
  void should_not_found_when_the_requester_is_not_the_owner() {
    Notification notification = unread(1L);

    assertThatThrownBy(() -> notification.markReadBy(OTHER_USER, clockAt(T0.plusSeconds(3))))
        .isInstanceOf(NotificationNotFoundException.class);
    assertThat(notification.isRead()).isFalse();
  }

  @Test
  void should_fail_identically_for_a_foreign_notification_and_a_missing_one() {
    Notification foreign = unread(1L);

    NotificationNotFoundException foreignFailure =
        catchNotFound(() -> foreign.markReadBy(OTHER_USER, clockAt(T0)));
    NotificationNotFoundException missingFailure = new NotificationNotFoundException(foreign.id());

    assertThat(foreignFailure).hasSameClassAs(missingFailure);
    assertThat(foreignFailure.getMessage()).isEqualTo(missingFailure.getMessage());
    assertThat(foreignFailure.notificationId()).isEqualTo(missingFailure.notificationId());
  }

  @Test
  void should_not_reveal_who_owns_a_foreign_notification_in_the_failure() {
    Notification foreign = unread(1L);

    NotificationNotFoundException failure =
        catchNotFound(() -> foreign.markReadBy(OTHER_USER, clockAt(T0)));

    assertThat(failure.getMessage()).doesNotContain(USER.toString());
    assertThat(failure.getMessage()).doesNotContain(OTHER_USER.toString());
  }

  @Test
  void should_report_who_owns_it_without_failing() {
    Notification notification = unread(1L);

    assertThat(notification.isOwnedBy(USER)).isTrue();
    assertThat(notification.isOwnedBy(OTHER_USER)).isFalse();
    assertThat(notification.isOwnedBy(UUID.randomUUID())).isFalse();
  }

  @Test
  void should_reject_a_missing_requester() {
    assertThatThrownBy(() -> unread(1L).markReadBy(null, clockAt(T0)))
        .isInstanceOf(InvalidValueException.class);
  }

  private static NotificationNotFoundException catchNotFound(Runnable action) {
    try {
      action.run();
    } catch (NotificationNotFoundException e) {
      return e;
    }
    throw new AssertionError("expected NotificationNotFoundException");
  }
}
