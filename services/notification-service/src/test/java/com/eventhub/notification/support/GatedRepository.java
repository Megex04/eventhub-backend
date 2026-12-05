package com.eventhub.notification.support;

import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The real repository, except that a test can hold one read of what a resuming stream missed until
 * it says so, or make it fail. That turns "something arrives while the stream is replaying" and
 * "the database fails on the second page" into things that happen when the test wants, not by luck.
 */
public final class GatedRepository implements NotificationRepository {

  private final NotificationRepository delegate;
  private final AtomicInteger resumeReads = new AtomicInteger();
  private volatile int gatedRead = -1;
  private volatile Mono<Void> gate = Mono.empty();
  private volatile int failingRead = -1;
  private volatile RuntimeException failure;

  public GatedRepository(NotificationRepository delegate) {
    this.delegate = delegate;
  }

  /** Back to a plain pass-through, and the count of reads back to zero. */
  public void reset() {
    resumeReads.set(0);
    gatedRead = -1;
    failingRead = -1;
    gate = Mono.empty();
    failure = null;
  }

  /** The {@code n}th read of what a stream missed (counted from 1) waits for {@code gate}. */
  public void holdResumeRead(int n, Mono<Void> gate) {
    this.gate = gate;
    this.gatedRead = n;
  }

  /** The {@code n}th read of what a stream missed fails with {@code error}. */
  public void failResumeRead(int n, RuntimeException error) {
    this.failure = error;
    this.failingRead = n;
  }

  @Override
  public Flux<Notification> findAfter(UUID userId, long afterCursor, int limit) {
    int read = resumeReads.incrementAndGet();
    if (read == failingRead) {
      return Flux.error(failure);
    }
    Flux<Notification> real = Flux.defer(() -> delegate.findAfter(userId, afterCursor, limit));
    return read == gatedRead ? gate.thenMany(real) : real;
  }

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
}
