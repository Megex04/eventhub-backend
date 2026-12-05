package com.eventhub.notification.infrastructure.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase.Command;
import com.eventhub.notification.application.service.StreamNotificationsService;
import com.eventhub.notification.application.service.StreamPolicy;
import com.eventhub.notification.infrastructure.adapter.out.live.InMemoryStreamSlots;
import com.eventhub.notification.infrastructure.adapter.out.live.SinkNotificationBroadcaster;
import com.eventhub.notification.support.NotificationSeed;
import com.eventhub.notification.support.PersistenceTest;
import io.r2dbc.pool.ConnectionPool;
import io.r2dbc.spi.ConnectionFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.TestPropertySource;
import reactor.test.subscriber.TestSubscriber;

/**
 * More open streams than connections in the pool: a stream that replays page after page takes a
 * connection for each page and returns it before the client has consumed it, so it never holds one
 * while it waits for the client.
 */
@PersistenceTest
@TestPropertySource(
    properties = {"spring.r2dbc.pool.initial-size=1", "spring.r2dbc.pool.max-size=2"})
class StreamsAndPoolIT {

  private static final int USERS = 8;
  private static final int PENDING_EACH = 1200;
  private static final Instant FAR = Instant.now().plus(Duration.ofHours(1));

  @Autowired private R2dbcNotificationRepository repository;
  @Autowired private DatabaseClient client;
  @Autowired private ConnectionFactory connectionFactory;

  @BeforeEach
  void emptyTable() {
    client.sql("TRUNCATE notification RESTART IDENTITY").then().block();
  }

  @Test
  void should_serve_more_open_streams_than_connections_when_none_holds_one_between_pages() {
    ConnectionPool pool = (ConnectionPool) connectionFactory;
    assertThat(pool.getMetrics().orElseThrow().getMaxAllocatedSize()).isEqualTo(2);
    List<UUID> users = new ArrayList<>();
    for (int i = 0; i < USERS; i++) {
      UUID user = UUID.randomUUID();
      users.add(user);
      seed(user, PENDING_EACH);
    }

    StreamNotificationsService service =
        new StreamNotificationsService(
            repository,
            new SinkNotificationBroadcaster(),
            new InMemoryStreamSlots(5),
            new StreamPolicy(500, 100, Duration.ofSeconds(20)),
            Clock.systemUTC(),
            closure -> {});
    // Eight streams, no demand: each reads its first page and then waits for its client.
    List<TestSubscriber<StreamEvent>> clients = new ArrayList<>();
    for (UUID user : users) {
      OpenStream stream = service.open(new Command(user, OptionalLong.of(0), FAR)).block();
      TestSubscriber<StreamEvent> waiting = TestSubscriber.builder().initialRequest(0).build();
      stream.events().subscribe(waiting);
      clients.add(waiting);
    }

    // Nobody holds a connection while they wait (the first pages are read and given back), so an
    // ordinary request is served at once ...
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(pool.getMetrics().orElseThrow().acquiredSize()).isZero());
    assertThat(repository.countUnread(users.get(0)).block(Duration.ofSeconds(5)))
        .isEqualTo(PENDING_EACH);
    // ... and when the clients finally read, every stream gets all of its notifications.
    clients.forEach(c -> c.request(Long.MAX_VALUE));
    for (TestSubscriber<StreamEvent> client : clients) {
      await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> client.getReceivedOnNext().size() >= PENDING_EACH);
      assertThat(client.getReceivedOnNext()).hasSize(PENDING_EACH);
      client.cancel();
    }
  }

  private void seed(UUID user, int count) {
    NotificationSeed.seed(client, user, count);
  }
}
