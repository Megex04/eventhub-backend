package com.eventhub.notification.infrastructure.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamEvent.NotificationEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.service.StreamNotificationsService;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.infrastructure.adapter.out.live.InMemoryStreamSlots;
import com.eventhub.notification.infrastructure.adapter.out.live.SinkNotificationBroadcaster;
import com.eventhub.notification.support.NotificationSeed;
import com.eventhub.notification.support.PersistenceTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.subscriber.TestSubscriber;

/** The resume of a stream, with the real repository: where the page size meets the database. */
@PersistenceTest
class ReplayOverR2dbcIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  private static final Instant FAR = Instant.now().plus(Duration.ofHours(1));

  @Autowired private R2dbcNotificationRepository repository;
  @Autowired private DatabaseClient client;

  private final AtomicInteger reads = new AtomicInteger();

  @BeforeEach
  void emptyTable() {
    client.sql("TRUNCATE notification RESTART IDENTITY").then().block();
  }

  @ParameterizedTest
  @ValueSource(ints = {499, 500, 501, 1000, 1001})
  void should_deliver_every_row_once_and_in_order_when_the_pending_are_around_a_page_boundary(
      int pending) {
    seed(USER, pending);

    List<Long> cursors = replay(USER, pending);

    assertThat(cursors).containsExactlyElementsOf(range(1, pending));
  }

  @Test
  void should_read_exactly_two_pages_when_there_are_500_pending() {
    seed(USER, 500);

    replay(USER, 500);

    // 500 rows fill a page, so a second read has to confirm that nothing is left.
    await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(reads).hasValue(2));
  }

  @Test
  void should_read_two_pages_when_there_are_501_pending() {
    seed(USER, 501);

    replay(USER, 501);

    assertThat(reads).hasValue(2);
  }

  @Test
  void should_read_one_page_when_there_are_fewer_than_500_pending() {
    seed(USER, 499);

    replay(USER, 499);

    assertThat(reads).hasValue(1);
  }

  // ---- helpers ----

  /** Replays everything for the user through a real stream use case and a counting repository. */
  private List<Long> replay(UUID user, int expected) {
    StreamNotificationsService service =
        new StreamNotificationsService(
            counting(repository),
            new SinkNotificationBroadcaster(),
            new InMemoryStreamSlots(5),
            new StreamPolicy(500, 100, Duration.ofSeconds(20)),
            Clock.systemUTC(),
            closure -> {});
    OpenStream stream = service.open(new Command(user, OptionalLong.of(0), FAR)).block();
    TestSubscriber<StreamEvent> received = TestSubscriber.create();
    stream.events().subscribe(received);
    // R2DBC answers asynchronously: wait until everything pending has arrived.
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> received.getReceivedOnNext().size() >= expected);
    List<Long> cursors =
        received.getReceivedOnNext().stream()
            .map(e -> ((NotificationEvent) e).notification().cursor())
            .toList();
    received.cancel();
    return cursors;
  }

  private void seed(UUID user, int count) {
    NotificationSeed.seed(client, user, count);
  }

  private NotificationRepository counting(NotificationRepository delegate) {
    return new NotificationRepository() {
      @Override
      public Mono<Notification> insertIfAbsent(NewNotification draft) {
        return delegate.insertIfAbsent(draft);
      }

      @Override
      public Mono<Notification> findById(UUID id) {
        return delegate.findById(id);
      }

      @Override
      public Mono<Notification> markRead(UUID userId, UUID id, Instant readAt) {
        return delegate.markRead(userId, id, readAt);
      }

      @Override
      public Mono<Long> markAllRead(UUID userId, Instant readAt) {
        return delegate.markAllRead(userId, readAt);
      }

      @Override
      public Mono<Long> countUnread(UUID userId) {
        return delegate.countUnread(userId);
      }

      @Override
      public Mono<NotificationPage> findPage(UUID userId, boolean unreadOnly, int page, int size) {
        return delegate.findPage(userId, unreadOnly, page, size);
      }

      @Override
      public Flux<Notification> findAfter(UUID userId, long afterCursor, int limit) {
        return Flux.defer(() -> {
          reads.incrementAndGet();
          return delegate.findAfter(userId, afterCursor, limit);
        });
      }
    };
  }

  private static List<Long> range(long from, long to) {
    return LongStream.rangeClosed(from, to).boxed().toList();
  }
}
