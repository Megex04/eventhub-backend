package com.eventhub.notification.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.Money;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * What every {@link NotificationRepository} must do, whatever stores the notifications. The
 * in-memory fake runs it in the unit tests and the R2DBC adapter runs the very same suite against
 * PostgreSQL, so the fake the use-case tests rely on cannot drift from the real thing.
 */
public abstract class NotificationRepositoryContract {

  protected static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
  protected static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  protected static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

  protected NotificationRepository repository;

  /** A repository with no notifications at all. */
  protected abstract NotificationRepository createRepository();

  @BeforeEach
  void createEmptyRepository() {
    repository = createRepository();
  }

  // ---- insertIfAbsent ----

  @Test
  void should_assign_increasing_cursors_when_notifications_are_inserted() {
    Notification first = insert(ALICE, "m-1");
    Notification second = insert(ALICE, "m-2");
    Notification third = insert(BOB, "m-3");

    assertThat(first.cursor()).isPositive();
    assertThat(second.cursor()).isGreaterThan(first.cursor());
    assertThat(third.cursor()).isGreaterThan(second.cursor());
  }

  @Test
  void should_return_empty_when_the_same_message_is_inserted_again_for_the_same_user() {
    insert(ALICE, "m-1");

    StepVerifier.create(repository.insertIfAbsent(draft(ALICE, "m-1", T0))).verifyComplete();

    assertThat(page(ALICE, false, 0, 10).totalElements()).isEqualTo(1);
  }

  @Test
  void should_insert_when_the_same_message_is_for_another_user() {
    insert(ALICE, "m-1");

    Notification forBob = insert(BOB, "m-1");

    assertThat(forBob.userId()).isEqualTo(BOB);
    assertThat(page(BOB, false, 0, 10).totalElements()).isEqualTo(1);
  }

  @Test
  void should_insert_exactly_once_when_the_same_message_arrives_concurrently() {
    List<Notification> inserted =
        Flux.range(0, 12)
            .flatMap(i ->
                repository
                    .insertIfAbsent(draft(ALICE, "same", T0))
                    .subscribeOn(Schedulers.parallel()))
            .collectList()
            .block();

    assertThat(inserted).hasSize(1);
    assertThat(page(ALICE, false, 0, 10).totalElements()).isEqualTo(1);
  }

  @Test
  void should_read_back_exactly_what_was_stored_when_found_by_id() {
    NewNotification draft = draft(ALICE, "m-1", T0.plusNanos(123_456_789));
    Notification stored = repository.insertIfAbsent(draft).block();

    Notification found = repository.findById(draft.id()).block();

    assertThat(found.id()).isEqualTo(stored.id());
    assertThat(found.cursor()).isEqualTo(stored.cursor());
    assertThat(found.userId()).isEqualTo(ALICE);
    assertThat(found.payload()).isEqualTo(draft.payload());
    assertThat(found.createdAt()).isEqualTo(draft.createdAt());
    assertThat(found.readAt()).isEmpty();
  }

  @Test
  void should_keep_the_exact_decimal_amount_when_a_payload_with_money_is_stored() {
    NewNotification draft = draftConfirmed(ALICE, "m-1", "10.10");
    repository.insertIfAbsent(draft).block();

    Notification found = repository.findById(draft.id()).block();

    assertThat(((NotificationPayload.BookingConfirmed) found.payload()).total())
        .isEqualTo(Money.of("10.10", "PEN"));
  }

  @Test
  void should_return_empty_when_the_id_does_not_exist() {
    StepVerifier.create(repository.findById(UUID.randomUUID())).verifyComplete();
  }

  // ---- findPage ----

  @Test
  void should_list_newest_first_and_report_the_totals_when_a_page_is_requested() {
    List<Notification> alices = insertMany(ALICE, 5);

    NotificationPage first = page(ALICE, false, 0, 2);

    assertThat(first.content())
        .extracting(Notification::cursor)
        .containsExactly(alices.get(4).cursor(), alices.get(3).cursor());
    assertThat(first.page()).isZero();
    assertThat(first.size()).isEqualTo(2);
    assertThat(first.totalElements()).isEqualTo(5);
    assertThat(first.totalPages()).isEqualTo(3);
  }

  @Test
  void should_list_the_remaining_ones_when_the_last_page_is_requested() {
    List<Notification> alices = insertMany(ALICE, 5);

    NotificationPage last = page(ALICE, false, 2, 2);

    assertThat(last.content())
        .extracting(Notification::cursor)
        .containsExactly(alices.get(0).cursor());
  }

  @Test
  void should_return_an_empty_page_when_the_page_is_beyond_the_last() {
    insertMany(ALICE, 3);

    NotificationPage beyond = page(ALICE, false, 5, 2);

    assertThat(beyond.content()).isEmpty();
    assertThat(beyond.totalElements()).isEqualTo(3);
  }

  @Test
  void should_never_list_another_users_notifications_when_two_users_have_some() {
    List<Notification> alices = insertMany(ALICE, 3);
    insertMany(BOB, 4);

    NotificationPage alicePage = page(ALICE, false, 0, 50);

    assertThat(alicePage.content()).extracting(Notification::userId).containsOnly(ALICE);
    assertThat(alicePage.totalElements()).isEqualTo(3);
    assertThat(alicePage.content())
        .extracting(Notification::id)
        .containsExactlyInAnyOrderElementsOf(alices.stream().map(Notification::id).toList());
  }

  @Test
  void should_page_each_user_independently_when_two_users_interleave_their_inserts() {
    for (int i = 0; i < 4; i++) {
      insert(ALICE, "a-" + i);
      insert(BOB, "b-" + i);
    }

    assertThat(page(ALICE, false, 0, 3).content()).hasSize(3);
    assertThat(page(ALICE, false, 1, 3).content()).hasSize(1);
    assertThat(page(BOB, false, 0, 3).content()).extracting(Notification::userId).containsOnly(BOB);
    assertThat(page(BOB, false, 1, 3).totalElements()).isEqualTo(4);
  }

  @Test
  void should_list_only_the_unread_ones_when_unread_only_is_requested() {
    List<Notification> alices = insertMany(ALICE, 4);
    repository.markRead(ALICE, alices.get(1).id(), T0.plusSeconds(5)).block();
    repository.markRead(ALICE, alices.get(3).id(), T0.plusSeconds(6)).block();

    NotificationPage unread = page(ALICE, true, 0, 10);

    assertThat(unread.content())
        .extracting(Notification::id)
        .containsExactly(alices.get(2).id(), alices.get(0).id());
    assertThat(unread.totalElements()).isEqualTo(2);
  }

  // ---- countUnread ----

  @Test
  void should_count_only_the_users_unread_notifications_when_two_users_have_some() {
    List<Notification> alices = insertMany(ALICE, 3);
    insertMany(BOB, 5);
    repository.markRead(ALICE, alices.get(0).id(), T0.plusSeconds(5)).block();

    assertThat(repository.countUnread(ALICE).block()).isEqualTo(2);
    assertThat(repository.countUnread(BOB).block()).isEqualTo(5);
  }

  @Test
  void should_count_zero_when_the_user_has_no_notifications() {
    assertThat(repository.countUnread(UUID.randomUUID()).block()).isZero();
  }

  // ---- markRead ----

  @Test
  void should_store_the_read_at_when_an_unread_notification_is_marked_read() {
    Notification stored = insert(ALICE, "m-1");

    Notification read = repository.markRead(ALICE, stored.id(), T0.plusSeconds(30)).block();

    assertThat(read.readAt()).contains(T0.plusSeconds(30));
    assertThat(repository.findById(stored.id()).block().readAt()).contains(T0.plusSeconds(30));
  }

  @Test
  void should_keep_the_first_read_at_when_it_is_marked_read_again() {
    Notification stored = insert(ALICE, "m-1");
    repository.markRead(ALICE, stored.id(), T0.plusSeconds(30)).block();

    Notification again = repository.markRead(ALICE, stored.id(), T0.plusSeconds(999)).block();

    assertThat(again.readAt()).contains(T0.plusSeconds(30));
    assertThat(repository.findById(stored.id()).block().readAt()).contains(T0.plusSeconds(30));
  }

  @Test
  void should_return_empty_when_marking_read_an_id_that_does_not_exist() {
    StepVerifier.create(repository.markRead(ALICE, UUID.randomUUID(), T0)).verifyComplete();
  }

  @Test
  void should_answer_empty_and_change_nothing_when_the_notification_belongs_to_somebody_else() {
    Notification bobs = insert(BOB, "m-1");

    StepVerifier.create(repository.markRead(ALICE, bobs.id(), T0.plusSeconds(30))).verifyComplete();

    assertThat(repository.findById(bobs.id()).block().isRead()).isFalse();
    assertThat(repository.countUnread(BOB).block()).isEqualTo(1);
  }

  @Test
  void should_round_trip_microseconds_when_created_at_and_read_at_have_them() {
    Instant micros = Instant.parse("2026-12-01T10:00:00.123456Z");
    NewNotification draft = draft(ALICE, "m-1", micros);
    repository.insertIfAbsent(draft).block();

    Notification read = repository.markRead(ALICE, draft.id(), micros.plusMillis(1_001)).block();

    assertThat(read.createdAt()).isEqualTo(micros);
    assertThat(read.readAt()).contains(Instant.parse("2026-12-01T10:00:01.124456Z"));
    assertThat(repository.findById(draft.id()).block().readAt())
        .contains(Instant.parse("2026-12-01T10:00:01.124456Z"));
  }

  @Test
  void should_have_one_winner_and_the_same_answer_for_everybody_when_marked_read_concurrently() {
    Notification stored = insert(ALICE, "m-1");

    List<Instant> answers =
        Flux.range(1, 16)
            .flatMap(i ->
                repository
                    .markRead(ALICE, stored.id(), T0.plusSeconds(i))
                    .subscribeOn(Schedulers.parallel()))
            .map(n -> n.readAt().orElseThrow())
            .collectList()
            .block();

    Instant winner = repository.findById(stored.id()).block().readAt().orElseThrow();
    assertThat(answers).hasSize(16).containsOnly(winner);
  }

  // ---- markAllRead ----

  @Test
  void should_mark_all_unread_ones_and_return_how_many_changed_when_marking_all_read() {
    insertMany(ALICE, 4);

    Long changed = repository.markAllRead(ALICE, T0.plusSeconds(10)).block();

    assertThat(changed).isEqualTo(4);
    assertThat(repository.countUnread(ALICE).block()).isZero();
  }

  @Test
  void should_not_touch_another_users_notifications_when_marking_all_read() {
    insertMany(ALICE, 2);
    insertMany(BOB, 3);

    repository.markAllRead(ALICE, T0.plusSeconds(10)).block();

    assertThat(repository.countUnread(BOB).block()).isEqualTo(3);
  }

  @Test
  void should_keep_the_original_read_at_and_count_only_the_new_ones_when_marking_all_read() {
    List<Notification> alices = insertMany(ALICE, 3);
    repository.markRead(ALICE, alices.get(0).id(), T0.plusSeconds(5)).block();

    Long changed = repository.markAllRead(ALICE, T0.plusSeconds(99)).block();

    assertThat(changed).isEqualTo(2);
    assertThat(repository.findById(alices.get(0).id()).block().readAt())
        .contains(T0.plusSeconds(5));
    assertThat(repository.findById(alices.get(1).id()).block().readAt())
        .contains(T0.plusSeconds(99));
  }

  @Test
  void should_change_nothing_and_return_zero_when_everything_is_already_read() {
    insertMany(ALICE, 2);
    repository.markAllRead(ALICE, T0.plusSeconds(10)).block();

    Long changed = repository.markAllRead(ALICE, T0.plusSeconds(20)).block();

    assertThat(changed).isZero();
  }

  @Test
  void should_return_zero_when_the_user_has_no_notifications() {
    assertThat(repository.markAllRead(UUID.randomUUID(), T0).block()).isZero();
  }

  @Test
  void should_count_each_notification_once_when_marking_all_read_runs_concurrently() {
    insertMany(ALICE, 20);

    List<Long> counts =
        Flux.range(1, 8)
            .flatMap(i ->
                repository.markAllRead(ALICE, T0.plusSeconds(i)).subscribeOn(Schedulers.parallel()))
            .collectList()
            .block();

    assertThat(counts.stream().mapToLong(Long::longValue).sum()).isEqualTo(20);
  }

  // ---- findAfter (what a reconnecting stream missed) ----

  @Test
  void should_return_the_ones_after_the_cursor_oldest_first_when_resuming() {
    List<Notification> alices = insertMany(ALICE, 5);

    List<Notification> missed =
        repository.findAfter(ALICE, alices.get(1).cursor(), 100).collectList().block();

    assertThat(missed)
        .extracting(Notification::cursor)
        .containsExactly(alices.get(2).cursor(), alices.get(3).cursor(), alices.get(4).cursor());
  }

  @Test
  void should_return_at_most_the_limit_starting_with_the_oldest_when_resuming() {
    List<Notification> alices = insertMany(ALICE, 5);

    List<Notification> missed = repository.findAfter(ALICE, 0, 2).collectList().block();

    assertThat(missed)
        .extracting(Notification::cursor)
        .containsExactly(alices.get(0).cursor(), alices.get(1).cursor());
  }

  @Test
  void should_exclude_the_cursor_itself_when_resuming() {
    List<Notification> alices = insertMany(ALICE, 2);

    List<Notification> missed =
        repository.findAfter(ALICE, alices.get(1).cursor(), 10).collectList().block();

    assertThat(missed).isEmpty();
  }

  @Test
  void should_return_nothing_when_the_cursor_is_beyond_the_newest() {
    insertMany(ALICE, 3);

    assertThat(repository.findAfter(ALICE, 1_000_000, 10).collectList().block()).isEmpty();
  }

  @Test
  void should_never_return_another_users_notifications_when_resuming() {
    insertMany(ALICE, 3);
    insertMany(BOB, 3);

    List<Notification> missed = repository.findAfter(ALICE, 0, 100).collectList().block();

    assertThat(missed).hasSize(3).extracting(Notification::userId).containsOnly(ALICE);
  }

  // ---- two users with mixed data: no operation crosses over ----

  @Test
  void
      should_keep_every_operation_inside_the_users_own_data_when_two_users_have_mixed_notifications() {
    // Interleaved on purpose, so a missing user filter cannot hide behind an ordering accident.
    Notification a1 = insert(ALICE, "a-1");
    Notification b1 = insert(BOB, "b-1");
    Notification b2 = insert(BOB, "b-2");
    Notification a2 = insert(ALICE, "a-2");
    Notification b3 = insert(BOB, "b-3");
    Notification a3 = insert(ALICE, "a-3");
    Notification b4 = insert(BOB, "b-4");
    repository.markRead(ALICE, a2.id(), T0.plusSeconds(1)).block();
    repository.markRead(BOB, b3.id(), T0.plusSeconds(2)).block();

    // counter
    assertThat(repository.countUnread(ALICE).block()).isEqualTo(2);
    assertThat(repository.countUnread(BOB).block()).isEqualTo(3);
    // listing, all and unread only
    assertThat(page(ALICE, false, 0, 50).content())
        .extracting(Notification::id)
        .containsExactly(a3.id(), a2.id(), a1.id());
    assertThat(page(BOB, true, 0, 50).content())
        .extracting(Notification::id)
        .containsExactly(b4.id(), b2.id(), b1.id());
    assertThat(page(ALICE, true, 0, 50).totalElements()).isEqualTo(2);
    // mark read: somebody else's notification is as if it did not exist
    StepVerifier.create(repository.markRead(ALICE, b1.id(), T0.plusSeconds(3))).verifyComplete();
    assertThat(repository.findById(b1.id()).block().isRead()).isFalse();
    // mark all read: only Alice's two unread ones change, and Bob keeps his three
    assertThat(repository.markAllRead(ALICE, T0.plusSeconds(4)).block()).isEqualTo(2);
    assertThat(repository.countUnread(ALICE).block()).isZero();
    assertThat(repository.countUnread(BOB).block()).isEqualTo(3);
    assertThat(repository.findById(b2.id()).block().isRead()).isFalse();
  }

  // ---- helpers ----

  protected Notification insert(UUID userId, String messageId) {
    return repository.insertIfAbsent(draft(userId, messageId, T0)).block();
  }

  protected List<Notification> insertMany(UUID userId, int count) {
    return java.util.stream.IntStream.range(0, count)
        .mapToObj(i -> insert(userId, userId + "-m-" + i + "-" + UUID.randomUUID()))
        .toList();
  }

  protected NotificationPage page(UUID userId, boolean unreadOnly, int page, int size) {
    return repository.findPage(userId, unreadOnly, page, size).block();
  }

  protected static NewNotification draft(UUID userId, String messageId, Instant createdAt) {
    return NewNotification.of(
        UUID.randomUUID(),
        userId,
        messageId,
        new NotificationPayload.BookingExpired(UUID.randomUUID(), UUID.randomUUID(), createdAt),
        createdAt);
  }

  protected static NewNotification draftConfirmed(UUID userId, String messageId, String amount) {
    return NewNotification.of(
        UUID.randomUUID(),
        userId,
        messageId,
        new NotificationPayload.BookingConfirmed(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Money.of(amount, "PEN"), T0),
        T0);
  }
}
