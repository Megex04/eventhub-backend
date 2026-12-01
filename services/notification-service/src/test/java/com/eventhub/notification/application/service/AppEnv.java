package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.out.InMemoryNotificationRepository;
import com.eventhub.notification.application.port.out.SequentialIdGenerator;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import com.eventhub.notification.infrastructure.adapter.out.live.InMemoryStreamSlots;
import com.eventhub.notification.infrastructure.adapter.out.live.SinkNotificationBroadcaster;
import com.eventhub.notification.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Everything a use-case test needs, wired by hand: the fake repository, the real in-memory
 * broadcaster and slot counter (they are plain Java), a clock and predictable ids.
 */
final class AppEnv {

  static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
  static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-0000000000a2");
  static final int MAX_STREAMS = 5;
  static final StreamPolicy POLICY = new StreamPolicy(500, 100, Duration.ofSeconds(20));

  final MutableClock clock = new MutableClock(NOW);
  final InMemoryNotificationRepository repository = new InMemoryNotificationRepository();
  final SinkNotificationBroadcaster broadcaster = new SinkNotificationBroadcaster();
  final InMemoryStreamSlots slots = new InMemoryStreamSlots(MAX_STREAMS);
  final SequentialIdGenerator ids = new SequentialIdGenerator(1);
  final RecordingStreamClosures closures = new RecordingStreamClosures();

  private int messages;

  StreamNotificationsService streams(StreamPolicy policy) {
    return new StreamNotificationsService(repository, broadcaster, slots, policy, clock, closures);
  }

  StreamNotificationsService streams() {
    return streams(POLICY);
  }

  /** Stored only: what a client that was away finds waiting in the database. */
  List<Notification> seed(UUID userId, int count) {
    return IntStream.range(0, count).mapToObj(i -> store(userId)).toList();
  }

  /** Stored and then published, as the consumer does it: what an open stream receives live. */
  Notification arrive(UUID userId) {
    Notification stored = store(userId);
    broadcaster.publish(stored).block();
    return stored;
  }

  /** Stored and published, but twice: an at-least-once duplicate reaching the broadcaster. */
  Notification arriveTwice(UUID userId) {
    Notification stored = store(userId);
    broadcaster.publish(stored).block();
    broadcaster.publish(stored).block();
    return stored;
  }

  private Notification store(UUID userId) {
    return repository.insertIfAbsent(draft(userId, "message-" + (++messages))).block();
  }

  NewNotification draft(UUID userId, String messageId) {
    return NewNotification.of(
        ids.newId(),
        userId,
        messageId,
        new NotificationPayload.BookingExpired(ids.newId(), ids.newId(), NOW),
        NOW);
  }
}
