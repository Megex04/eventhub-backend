package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.GatedRepository;
import com.eventhub.notification.support.GatedRepositoryConfig;
import com.eventhub.notification.support.NotificationSeed;
import com.eventhub.notification.support.SseClient;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

/**
 * Resuming with {@code Last-Event-ID} over real HTTP: every notification the client missed arrives
 * exactly once and in order, also those that are stored while the missed ones are still being read.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
@Import(GatedRepositoryConfig.class)
@Timeout(60)
class StreamResumeIT extends StreamIT {

  private static final int PENDING = 1_200;
  private static final int ARRIVING = 30;

  @Autowired private GatedRepository gated;
  @Autowired private DatabaseClient database;

  @BeforeEach
  void plainRepository() {
    gated.reset();
  }

  @Test
  void should_deliver_every_pending_and_every_new_notification_once_and_in_order_when_resuming() {
    UUID user = UUID.randomUUID();
    NotificationSeed.seed(database, user, PENDING);
    CompletableFuture<Void> secondPage = new CompletableFuture<>();
    // The second page of the replay waits: what is stored meanwhile must still arrive, once.
    gated.holdResumeRead(2, Mono.fromFuture(secondPage));

    try (SseClient sse = resume(user, 0)) {
      List<SseClient.Event> received = new ArrayList<>(sse.nextNotifications(1));
      List<Notification> arriving = new ArrayList<>();
      for (int i = 0; i < ARRIVING; i++) {
        arriving.add(recorder.expired(user));
      }
      secondPage.complete(null);
      received.addAll(sse.nextNotifications(PENDING + ARRIVING - 1));

      List<Long> cursors = received.stream().map(e -> Long.parseLong(e.id())).toList();
      assertThat(cursors).hasSize(PENDING + ARRIVING).doesNotHaveDuplicates().isSorted();
      assertThat(cursors.subList(PENDING, PENDING + ARRIVING))
          .containsExactlyElementsOf(arriving.stream().map(Notification::cursor).toList());
    }
  }

  @Test
  void should_deliver_only_what_follows_the_given_id_when_resuming_from_the_middle() {
    UUID user = UUID.randomUUID();
    Notification first = recorder.expired(user);
    Notification second = recorder.expired(user);
    Notification third = recorder.expired(user);

    try (SseClient sse = resume(user, first.cursor())) {
      assertThat(sse.nextNotifications(2))
          .extracting(SseClient.Event::id)
          .containsExactly(Long.toString(second.cursor()), Long.toString(third.cursor()));
    }
  }

  @Test
  void should_send_nothing_from_the_past_when_there_is_no_last_event_id() {
    UUID user = UUID.randomUUID();
    recorder.expired(user);

    try (SseClient sse = open(user)) {
      Notification live = recorder.expired(user);

      assertThat(sse.nextNotifications(1))
          .singleElement()
          .satisfies(e -> assertThat(e.id()).isEqualTo(Long.toString(live.cursor())));
    }
  }

  @Test
  void should_replay_nothing_and_stay_live_when_the_id_is_beyond_the_newest() {
    UUID user = UUID.randomUUID();
    recorder.expired(user);

    try (SseClient sse = resume(user, 999_999_999_999_999_999L)) {
      Notification live = recorder.expired(user);

      assertThat(sse.nextNotifications(1))
          .singleElement()
          .satisfies(e -> assertThat(e.id()).isEqualTo(Long.toString(live.cursor())));
    }
  }
}
