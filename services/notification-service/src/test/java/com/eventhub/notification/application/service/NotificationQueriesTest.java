package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.BOB;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.ListNotificationsUseCase.Query;
import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationNotFoundException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/** List, unread count, mark read and mark all read. */
class NotificationQueriesTest {

  private final AppEnv env = new AppEnv();
  private final ListNotificationsService list = new ListNotificationsService(env.repository);
  private final GetUnreadCountService unread = new GetUnreadCountService(env.repository);
  private final MarkNotificationReadService markRead =
      new MarkNotificationReadService(env.repository, env.clock);
  private final MarkAllReadService markAll = new MarkAllReadService(env.repository, env.clock);

  // ---- list ----

  @Test
  void should_list_newest_first_with_the_totals_when_the_user_has_notifications() {
    List<Notification> stored = env.seed(ALICE, 5);
    env.seed(BOB, 3);

    StepVerifier.create(list.list(new Query(ALICE, false, 0, 2)))
        .assertNext(page -> {
          assertThat(page.content())
              .extracting(Notification::cursor)
              .containsExactly(stored.get(4).cursor(), stored.get(3).cursor());
          assertThat(page.totalElements()).isEqualTo(5);
          assertThat(page.totalPages()).isEqualTo(3);
        })
        .verifyComplete();
  }

  @Test
  void should_list_only_the_unread_when_asked() {
    List<Notification> stored = env.seed(ALICE, 3);
    markRead.markRead(ALICE, stored.get(0).id()).block();

    NotificationPage page = list.list(new Query(ALICE, true, 0, 10)).block();

    assertThat(page.content())
        .extracting(Notification::id)
        .containsExactly(stored.get(2).id(), stored.get(1).id());
  }

  @ParameterizedTest
  @CsvSource({"-1,20", "0,0", "0,-5", "0,101", "0,1000"})
  void should_reject_the_query_when_page_or_size_is_out_of_range(int page, int size) {
    StepVerifier.create(list.list(new Query(ALICE, false, page, size)))
        .expectError(InvalidValueException.class)
        .verify();
  }

  @ParameterizedTest
  @CsvSource({"0,1", "0,100", "7,50"})
  void should_accept_the_page_when_page_and_size_are_at_their_limits(int page, int size) {
    StepVerifier.create(list.list(new Query(ALICE, false, page, size)))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void should_compute_total_pages_rounding_up_and_zero_when_empty() {
    assertThat(new NotificationPage(List.of(), 0, 20, 0).totalPages()).isZero();
    assertThat(new NotificationPage(List.of(), 0, 20, 20).totalPages()).isEqualTo(1);
    assertThat(new NotificationPage(List.of(), 0, 20, 21).totalPages()).isEqualTo(2);
  }

  // ---- unread count ----

  @Test
  void should_count_only_the_users_unread_when_two_users_have_some() {
    List<Notification> stored = env.seed(ALICE, 3);
    env.seed(BOB, 4);
    markRead.markRead(ALICE, stored.get(1).id()).block();

    StepVerifier.create(unread.unreadCount(ALICE)).expectNext(2L).verifyComplete();
    StepVerifier.create(unread.unreadCount(BOB)).expectNext(4L).verifyComplete();
  }

  // ---- mark read ----

  @Test
  void should_mark_it_read_at_the_clock_time_when_it_is_unread() {
    Notification stored = env.seed(ALICE, 1).get(0);
    env.clock.set(NOW.plusSeconds(90));

    StepVerifier.create(markRead.markRead(ALICE, stored.id()))
        .assertNext(read -> assertThat(read.readAt()).contains(NOW.plusSeconds(90)))
        .verifyComplete();
  }

  @Test
  void should_keep_the_original_read_at_when_it_is_marked_read_a_second_time() {
    Notification stored = env.seed(ALICE, 1).get(0);
    env.clock.set(NOW.plusSeconds(90));
    markRead.markRead(ALICE, stored.id()).block();
    env.clock.set(NOW.plusSeconds(900));

    StepVerifier.create(markRead.markRead(ALICE, stored.id()))
        .assertNext(read -> assertThat(read.readAt()).contains(NOW.plusSeconds(90)))
        .verifyComplete();
  }

  @Test
  void should_truncate_the_read_at_to_microseconds_when_the_clock_has_nanoseconds() {
    Notification stored = env.seed(ALICE, 1).get(0);
    env.clock.set(NOW.plusNanos(123_456_789));

    Notification read = markRead.markRead(ALICE, stored.id()).block();

    assertThat(read.readAt().orElseThrow().getNano()).isEqualTo(123_456_000);
  }

  @Test
  void should_answer_not_found_when_the_notification_belongs_to_somebody_else() {
    Notification bobs = env.seed(BOB, 1).get(0);

    StepVerifier.create(markRead.markRead(ALICE, bobs.id()))
        .expectError(NotificationNotFoundException.class)
        .verify();
    assertThat(env.repository.findById(bobs.id()).block().isRead()).isFalse();
  }

  @Test
  void should_answer_the_same_when_the_notification_is_somebody_elses_or_missing() {
    Notification bobs = env.seed(BOB, 1).get(0);

    Throwable foreign = markRead.markRead(ALICE, bobs.id()).materialize().block().getThrowable();
    Throwable missing = markRead.markRead(ALICE, missingId()).materialize().block().getThrowable();

    assertThat(foreign).isInstanceOf(NotificationNotFoundException.class);
    assertThat(missing).isInstanceOf(NotificationNotFoundException.class);
    String uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    assertThat(foreign.getMessage().replaceAll(uuid, "ID"))
        .isEqualTo(missing.getMessage().replaceAll(uuid, "ID"));
  }

  @Test
  void should_answer_not_found_when_the_notification_does_not_exist() {
    StepVerifier.create(markRead.markRead(ALICE, missingId()))
        .expectError(NotificationNotFoundException.class)
        .verify();
  }

  @Test
  void should_answer_every_caller_with_the_winning_read_at_when_marked_read_concurrently() {
    Notification stored = env.seed(ALICE, 1).get(0);

    List<java.time.Instant> answers =
        Flux.range(1, 12)
            .flatMap(i -> {
              env.clock.advance(Duration.ofSeconds(1));
              return markRead.markRead(ALICE, stored.id()).subscribeOn(Schedulers.parallel());
            })
            .map(n -> n.readAt().orElseThrow())
            .collectList()
            .block();

    java.time.Instant winner = env.repository.findById(stored.id()).block().readAt().orElseThrow();
    assertThat(answers).hasSize(12).containsOnly(winner);
  }

  // ---- mark all read ----

  @Test
  void should_report_how_many_changed_when_marking_all_read() {
    env.seed(ALICE, 3);
    env.seed(BOB, 2);

    StepVerifier.create(markAll.markAllRead(ALICE)).expectNext(3L).verifyComplete();
    assertThat(env.repository.countUnread(BOB).block()).isEqualTo(2);
  }

  @Test
  void should_report_zero_when_marking_all_read_a_second_time() {
    env.seed(ALICE, 3);
    markAll.markAllRead(ALICE).block();

    StepVerifier.create(markAll.markAllRead(ALICE)).expectNext(0L).verifyComplete();
  }

  @Test
  void should_keep_the_original_read_at_of_the_ones_already_read_when_marking_all_read() {
    List<Notification> stored = env.seed(ALICE, 2);
    env.clock.set(NOW.plusSeconds(10));
    markRead.markRead(ALICE, stored.get(0).id()).block();
    env.clock.set(NOW.plusSeconds(500));

    markAll.markAllRead(ALICE).block();

    assertThat(env.repository.findById(stored.get(0).id()).block().readAt())
        .contains(NOW.plusSeconds(10));
    assertThat(env.repository.findById(stored.get(1).id()).block().readAt())
        .contains(NOW.plusSeconds(500));
  }

  private static UUID missingId() {
    return UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");
  }
}
