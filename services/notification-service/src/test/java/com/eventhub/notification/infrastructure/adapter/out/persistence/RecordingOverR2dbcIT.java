package com.eventhub.notification.infrastructure.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.service.RecordNotificationService;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.PersistenceTest;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * The recording of an event over the real database: idempotency under a race, what a stream can see
 * at the moment of the live emission, and the gaps in the cursor.
 */
@PersistenceTest
class RecordingOverR2dbcIT {

  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

  @Autowired private R2dbcNotificationRepository repository;
  @Autowired private DatabaseClient client;
  @Autowired private Environment environment;

  private final List<Throwable> failures = new CopyOnWriteArrayList<>();

  private ConnectionFactory fresh;

  @BeforeEach
  void emptyTable() {
    client.sql("TRUNCATE notification RESTART IDENTITY").then().block();
    // Built and warmed up here, on the test's thread: loading the driver is blocking I/O that must
    // not happen on an event loop (BlockHound would, rightly, object).
    fresh =
        ConnectionFactories.get(
            ConnectionFactoryOptions.parse(environment.getRequiredProperty("spring.r2dbc.url"))
                .mutate()
                .option(
                    ConnectionFactoryOptions.USER,
                    environment.getRequiredProperty("spring.r2dbc.username"))
                .option(
                    ConnectionFactoryOptions.PASSWORD,
                    environment.getRequiredProperty("spring.r2dbc.password"))
                .build());
    Mono.usingWhen(fresh.create(), connection -> Mono.just(1), Connection::close).block();
  }

  @Test
  void should_store_one_row_and_publish_once_when_the_same_message_is_recorded_concurrently() {
    for (int round = 0; round < 10; round++) {
      AtomicInteger published = new AtomicInteger();
      RecordNotificationService service = service(counting(published));
      Command command = confirmed("message-" + round);

      List<Result> results =
          Flux.range(0, 6)
              .flatMap(i -> service.record(command).subscribeOn(Schedulers.parallel()))
              .collectList()
              .block();

      assertThat(results).filteredOn(Result.Recorded.class::isInstance).hasSize(1);
      assertThat(results).filteredOn(Result.Duplicate.class::isInstance).hasSize(5);
      assertThat(published).hasValue(1);
    }
    assertThat(rows()).isEqualTo(10);
    assertThat(failures).isEmpty();
  }

  @Test
  void should_see_the_row_from_another_connection_when_the_live_emission_happens() {
    List<Long> visibleFromAnotherConnection = new CopyOnWriteArrayList<>();
    NotificationBroadcaster observing =
        new NotificationBroadcaster() {
          @Override
          public Mono<Void> publish(Notification notification) {
            return countFromAFreshConnection(notification.id())
                .doOnNext(visibleFromAnotherConnection::add)
                .then();
          }

          @Override
          public Flux<Notification> subscribe(UUID userId) {
            return Flux.never();
          }
        };

    service(observing).record(confirmed("message-1")).block();

    assertThat(failures)
        .as("a failure while publishing is swallowed, so look at it first")
        .isEmpty();
    // A connection that did not write the row finds it: it was committed before it was announced.
    assertThat(visibleFromAnotherConnection).containsExactly(1L);
  }

  @Test
  void should_leave_a_gap_in_the_cursor_for_each_conflicting_insert_when_it_is_measured() {
    long first = insertOne("m-1");
    long second = insertOne("m-2");
    // Two redeliveries: nothing is stored, but each one still took a value from the sequence.
    insertOne("m-1");
    insertOne("m-2");
    long third = insertOne("m-3");

    assertThat(second).isGreaterThan(first);
    assertThat(second - first).isEqualTo(1);
    assertThat(third - second - 1)
        .as("values consumed by the two conflicting inserts")
        .isEqualTo(2);
  }

  @Test
  void should_keep_the_cursors_increasing_and_leave_no_row_when_conflicts_are_interleaved() {
    List<Long> cursors = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      cursors.add(insertOne("m-" + i));
      insertOne("m-" + i);
    }

    assertThat(cursors).isSorted().doesNotHaveDuplicates();
    assertThat(rows()).isEqualTo(5);
  }

  // ---- helpers ----

  private long insertOne(String messageId) {
    Notification stored =
        repository
            .insertIfAbsent(
                com.eventhub.notification.domain.NewNotification.of(
                    UUID.randomUUID(),
                    USER,
                    messageId,
                    new com.eventhub.notification.domain.NotificationPayload.BookingExpired(
                        UUID.randomUUID(), UUID.randomUUID(), java.time.Instant.EPOCH),
                    java.time.Instant.EPOCH))
            .block();
    return stored == null ? -1 : stored.cursor();
  }

  private long rows() {
    return client
        .sql("SELECT count(*) AS n FROM notification")
        .map(row -> row.get("n", Long.class))
        .one()
        .block();
  }

  private RecordNotificationService service(NotificationBroadcaster broadcaster) {
    return new RecordNotificationService(
        repository, broadcaster, UUID::randomUUID, Clock.systemUTC(), (n, e) -> failures.add(e));
  }

  private static NotificationBroadcaster counting(AtomicInteger published) {
    return new NotificationBroadcaster() {
      @Override
      public Mono<Void> publish(Notification notification) {
        published.incrementAndGet();
        return Mono.empty();
      }

      @Override
      public Flux<Notification> subscribe(UUID userId) {
        return Flux.never();
      }
    };
  }

  /** A connection of its own, outside the pool, as another process would have. */
  private Mono<Long> countFromAFreshConnection(UUID id) {
    return Mono.usingWhen(
        fresh.create(),
        (Connection connection) ->
            Flux.from(
                    connection
                        .createStatement("SELECT count(*) AS n FROM notification WHERE id = $1")
                        .bind(0, id)
                        .execute())
                .flatMap(result -> result.map(row -> row.get("n", Long.class)))
                .next(),
        Connection::close);
  }

  private static Command confirmed(String messageId) {
    Map<String, Object> data = new HashMap<>();
    data.put("bookingId", UUID.randomUUID().toString());
    data.put("userId", USER.toString());
    data.put("eventId", UUID.randomUUID().toString());
    data.put("paymentId", UUID.randomUUID().toString());
    data.put("total", Map.of("amount", "10.10", "currency", "PEN"));
    data.put("confirmedAt", "2026-12-01T10:00:00Z");
    return new Command(messageId, "BookingConfirmed", data);
  }
}
