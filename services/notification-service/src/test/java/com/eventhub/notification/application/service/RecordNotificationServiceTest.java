package com.eventhub.notification.application.service;

import static com.eventhub.notification.application.service.AppEnv.ALICE;
import static com.eventhub.notification.application.service.AppEnv.BOB;
import static com.eventhub.notification.application.service.AppEnv.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.domain.BookingEventMapping.Outcome.Reason;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import com.eventhub.notification.domain.NotificationType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RecordNotificationServiceTest {

  private final AppEnv env = new AppEnv();
  private final List<Boolean> visibleWhenPublished = new CopyOnWriteArrayList<>();
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();
  private final RecordNotificationService service =
      new RecordNotificationService(
          env.repository,
          new ObservingBroadcaster(),
          env.ids,
          env.clock,
          (notification, error) -> failures.add(error));

  @Test
  void should_store_and_report_the_notification_when_a_confirmed_booking_arrives() {
    StepVerifier.create(service.record(confirmed("message-1", ALICE)))
        .assertNext(result -> {
          Notification stored = ((Result.Recorded) result).notification();
          assertThat(stored.cursor()).isPositive();
          assertThat(stored.userId()).isEqualTo(ALICE);
          assertThat(stored.type()).isEqualTo(NotificationType.BOOKING_CONFIRMED);
          assertThat(stored.createdAt()).isEqualTo(NOW);
        })
        .verifyComplete();
  }

  @Test
  void should_publish_to_the_open_streams_only_after_the_row_is_stored_when_it_is_recorded() {
    service.record(confirmed("message-1", ALICE)).block();

    // At the moment of publishing, the row was already visible from the store: it is committed.
    assertThat(visibleWhenPublished).containsExactly(true);
  }

  @Test
  void should_deliver_the_live_notification_to_a_subscribed_stream_when_it_is_recorded() {
    List<Notification> live = new ArrayList<>();
    env.broadcaster.subscribe(ALICE).subscribe(live::add);
    RecordNotificationService real =
        new RecordNotificationService(
            env.repository, env.broadcaster, env.ids, env.clock, (n, e) -> failures.add(e));

    real.record(confirmed("message-1", ALICE)).block();

    assertThat(live).hasSize(1);
    assertThat(live.get(0).payload()).isInstanceOf(NotificationPayload.BookingConfirmed.class);
  }

  @Test
  void should_neither_store_nor_publish_a_second_time_when_the_message_is_redelivered() {
    service.record(confirmed("message-1", ALICE)).block();

    StepVerifier.create(service.record(confirmed("message-1", ALICE)))
        .expectNext(new Result.Duplicate())
        .verifyComplete();

    assertThat(visibleWhenPublished).hasSize(1);
    assertThat(env.repository.countUnread(ALICE).block()).isEqualTo(1);
  }

  @Test
  void should_notify_each_user_once_when_the_same_message_id_belongs_to_two_users() {
    service.record(confirmed("message-1", ALICE)).block();

    StepVerifier.create(service.record(confirmed("message-1", BOB)))
        .assertNext(result -> assertThat(result).isInstanceOf(Result.Recorded.class))
        .verifyComplete();
  }

  @Test
  void should_record_exactly_once_when_the_same_message_is_processed_concurrently() {
    List<Result> results =
        Flux.range(0, 10)
            .flatMap(i ->
                service
                    .record(confirmed("message-1", ALICE))
                    .subscribeOn(reactor.core.scheduler.Schedulers.parallel()))
            .collectList()
            .block();

    assertThat(results).filteredOn(Result.Recorded.class::isInstance).hasSize(1);
    assertThat(results).filteredOn(Result.Duplicate.class::isInstance).hasSize(9);
    assertThat(visibleWhenPublished).hasSize(1);
  }

  @Test
  void should_ignore_without_storing_when_the_event_does_not_notify() {
    StepVerifier.create(service.record(new Command("message-1", "BookingCreated", Map.of())))
        .expectNext(new Result.Ignored("BookingCreated", Reason.NO_NOTIFICATION_FOR_TYPE))
        .verifyComplete();

    assertThat(env.repository.countUnread(ALICE).block()).isZero();
    assertThat(visibleWhenPublished).isEmpty();
  }

  @Test
  void should_ignore_without_storing_when_the_event_type_is_unknown() {
    StepVerifier.create(service.record(new Command("message-1", "Mystery", Map.of())))
        .expectNext(new Result.Ignored("Mystery", Reason.UNKNOWN_TYPE))
        .verifyComplete();

    assertThat(visibleWhenPublished).isEmpty();
  }

  @Test
  void should_fail_with_an_invalid_value_and_store_nothing_when_a_required_field_is_missing() {
    Map<String, Object> data = confirmedData(ALICE);
    data.remove("paymentId");

    StepVerifier.create(service.record(new Command("message-1", "BookingConfirmed", data)))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(InvalidValueException.class)
                .hasFieldOrPropertyWithValue("field", "paymentId"))
        .verify();

    assertThat(env.repository.countUnread(ALICE).block()).isZero();
    assertThat(visibleWhenPublished).isEmpty();
  }

  @Test
  void should_fail_as_a_signal_and_not_throw_when_the_command_is_malformed() {
    Mono<Result> result = service.record(new Command("message-1", "BookingConfirmed", null));

    StepVerifier.create(result).expectError(InvalidValueException.class).verify();
  }

  @Test
  void should_stamp_the_notification_with_the_clock_time_when_it_is_recorded() {
    env.clock.set(NOW.plus(Duration.ofMinutes(7)));

    Result result = service.record(confirmed("message-1", ALICE)).block();

    assertThat(((Result.Recorded) result).notification().createdAt())
        .isEqualTo(NOW.plus(Duration.ofMinutes(7)));
  }

  // ---- publishing never fails the use case ----

  @Test
  void should_still_ack_and_store_when_the_broadcaster_fails_with_an_error_signal() {
    RecordNotificationService failing =
        serviceWith(
            new FixedBroadcaster(Mono.error(new IllegalStateException("subscriber blew up"))));

    StepVerifier.create(failing.record(confirmed("message-1", ALICE)))
        .assertNext(result -> assertThat(result).isInstanceOf(Result.Recorded.class))
        .verifyComplete();

    assertThat(env.repository.countUnread(ALICE).block()).isEqualTo(1);
    assertThat(failures).hasSize(1);
    assertThat(failures.get(0)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void should_still_ack_when_the_broadcaster_throws_instead_of_returning_a_signal() {
    RecordNotificationService throwing =
        serviceWith(
            new NotificationBroadcaster() {
              @Override
              public Mono<Void> publish(Notification notification) {
                throw new IllegalStateException("thrown on assembly");
              }

              @Override
              public Flux<Notification> subscribe(UUID userId) {
                return Flux.never();
              }
            });

    StepVerifier.create(throwing.record(confirmed("message-1", ALICE)))
        .assertNext(result -> assertThat(result).isInstanceOf(Result.Recorded.class))
        .verifyComplete();

    assertThat(failures).hasSize(1);
  }

  @Test
  void should_report_the_failure_with_the_notification_when_the_broadcaster_fails() {
    List<Notification> reported = new ArrayList<>();
    RecordNotificationService failing =
        new RecordNotificationService(
            env.repository,
            new FixedBroadcaster(Mono.error(new IllegalStateException("x"))),
            env.ids,
            env.clock,
            (notification, error) -> reported.add(notification));

    Result result = failing.record(confirmed("message-1", ALICE)).block();

    assertThat(reported).containsExactly(((Result.Recorded) result).notification());
  }

  @Test
  void should_deliver_to_the_other_streams_when_one_subscriber_fails() {
    List<Notification> healthy = new ArrayList<>();
    env.broadcaster
        .subscribe(ALICE)
        .subscribe(
            notification -> {
              throw new IllegalStateException("this subscriber always fails");
            },
            error -> {});
    env.broadcaster.subscribe(ALICE).subscribe(healthy::add);
    RecordNotificationService real =
        new RecordNotificationService(
            env.repository, env.broadcaster, env.ids, env.clock, (n, e) -> failures.add(e));

    StepVerifier.create(real.record(confirmed("message-1", ALICE)))
        .assertNext(result -> assertThat(result).isInstanceOf(Result.Recorded.class))
        .verifyComplete();
    real.record(confirmed("message-2", ALICE)).block();

    assertThat(healthy).hasSize(2);
    assertThat(env.broadcaster.subscribers()).isEqualTo(1);
  }

  private RecordNotificationService serviceWith(NotificationBroadcaster broadcaster) {
    return new RecordNotificationService(
        env.repository,
        broadcaster,
        env.ids,
        env.clock,
        (notification, error) -> failures.add(error));
  }

  /** Answers every publish with the given signal. */
  private record FixedBroadcaster(Mono<Void> answer) implements NotificationBroadcaster {

    @Override
    public Mono<Void> publish(Notification notification) {
      return answer;
    }

    @Override
    public Flux<Notification> subscribe(UUID userId) {
      return Flux.never();
    }
  }

  // ---- fixtures ----

  private static Command confirmed(String messageId, UUID userId) {
    return new Command(messageId, "BookingConfirmed", confirmedData(userId));
  }

  private static Map<String, Object> confirmedData(UUID userId) {
    Map<String, Object> data = new HashMap<>();
    data.put("bookingId", "00000000-0000-4000-8000-0000000000b1");
    data.put("userId", userId.toString());
    data.put("eventId", "00000000-0000-4000-8000-0000000000e1");
    data.put("paymentId", "00000000-0000-4000-8000-0000000000c1");
    data.put("total", Map.of("amount", "150.00", "currency", "PEN"));
    data.put("confirmedAt", "2026-12-01T10:00:00Z");
    return data;
  }

  /** Delegates to the real broadcaster and notes whether the row was stored when it was told. */
  private final class ObservingBroadcaster implements NotificationBroadcaster {

    @Override
    public Mono<Void> publish(Notification notification) {
      visibleWhenPublished.add(env.repository.contains(notification.id()));
      return env.broadcaster.publish(notification);
    }

    @Override
    public Flux<Notification> subscribe(UUID userId) {
      return env.broadcaster.subscribe(userId);
    }
  }
}
