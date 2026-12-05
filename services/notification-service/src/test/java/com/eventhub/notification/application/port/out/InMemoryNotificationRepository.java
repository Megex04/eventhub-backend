package com.eventhub.notification.application.port.out;

import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntConsumer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Fake of {@link NotificationRepository} for the unit tests: same behaviour as the contract
 * demands, plus hooks that let a test make something happen at an exact point of a read (a
 * notification arriving between two pages) or make a read fail.
 */
public final class InMemoryNotificationRepository implements NotificationRepository {

  private final List<Notification> rows = new ArrayList<>();
  private final Set<String> sources = new HashSet<>();
  private long lastCursor;

  private IntConsumer beforeFindAfter = call -> {};
  private IntConsumer afterFindAfter = call -> {};
  private int findAfterCalls;
  private RuntimeException findAfterFailure;

  /** Runs just before each resume read, with the number of the read (1, 2, ...). */
  public InMemoryNotificationRepository beforeFindAfter(IntConsumer hook) {
    this.beforeFindAfter = hook;
    return this;
  }

  /**
   * Runs right after the rows of a resume read were chosen and before they are delivered: whatever
   * the hook stores is not in that read, so only the live source can deliver it.
   */
  public InMemoryNotificationRepository afterFindAfter(IntConsumer hook) {
    this.afterFindAfter = hook;
    return this;
  }

  public InMemoryNotificationRepository failFindAfterWith(RuntimeException failure) {
    this.findAfterFailure = failure;
    return this;
  }

  public synchronized int findAfterCalls() {
    return findAfterCalls;
  }

  public synchronized boolean contains(UUID id) {
    return rows.stream().anyMatch(n -> n.id().equals(id));
  }

  @Override
  public Mono<Notification> insertIfAbsent(NewNotification draft) {
    return Mono.fromSupplier(() -> insertNow(draft));
  }

  private synchronized Notification insertNow(NewNotification draft) {
    if (!sources.add(draft.userId() + "|" + draft.sourceMessageId())) {
      return null;
    }
    Notification stored = draft.persistedWith(++lastCursor);
    rows.add(stored);
    return copy(stored);
  }

  @Override
  public Mono<Notification> findById(UUID id) {
    return Mono.fromSupplier(() -> findNow(id));
  }

  private synchronized Notification findNow(UUID id) {
    return rows.stream().filter(n -> n.id().equals(id)).findFirst().map(this::copy).orElse(null);
  }

  @Override
  public Mono<Notification> markRead(UUID userId, UUID id, Instant readAt) {
    return Mono.fromSupplier(() -> markReadNow(userId, id, readAt));
  }

  private synchronized Notification markReadNow(UUID userId, UUID id, Instant readAt) {
    return rows.stream()
        .filter(n -> n.id().equals(id) && n.isOwnedBy(userId))
        .findFirst()
        .map(n -> {
          n.markRead(Clock.fixed(readAt, ZoneOffset.UTC));
          return copy(n);
        })
        .orElse(null);
  }

  @Override
  public Mono<Long> markAllRead(UUID userId, Instant readAt) {
    return Mono.fromSupplier(() -> markAllNow(userId, readAt));
  }

  private synchronized long markAllNow(UUID userId, Instant readAt) {
    Clock clock = Clock.fixed(readAt, ZoneOffset.UTC);
    return rows.stream().filter(n -> n.isOwnedBy(userId)).filter(n -> n.markRead(clock)).count();
  }

  @Override
  public Mono<Long> countUnread(UUID userId) {
    return Mono.fromSupplier(() -> {
      synchronized (this) {
        return rows.stream().filter(n -> n.isOwnedBy(userId) && !n.isRead()).count();
      }
    });
  }

  @Override
  public Mono<NotificationPage> findPage(UUID userId, boolean unreadOnly, int page, int size) {
    return Mono.fromSupplier(() -> pageNow(userId, unreadOnly, page, size));
  }

  private synchronized NotificationPage pageNow(
      UUID userId, boolean unreadOnly, int page, int size) {
    List<Notification> matching =
        rows.stream()
            .filter(n -> n.isOwnedBy(userId))
            .filter(n -> !unreadOnly || !n.isRead())
            .sorted(Comparator.comparingLong(Notification::cursor).reversed())
            .toList();
    List<Notification> content =
        matching.stream().skip((long) page * size).limit(size).map(this::copy).toList();
    return new NotificationPage(content, page, size, matching.size());
  }

  @Override
  public Flux<Notification> findAfter(UUID userId, long afterCursor, int limit) {
    return Flux.defer(() -> {
      int call = nextFindAfterCall();
      beforeFindAfter.accept(call);
      if (findAfterFailure != null) {
        return Flux.error(findAfterFailure);
      }
      List<Notification> snapshot = afterNow(userId, afterCursor, limit);
      afterFindAfter.accept(call);
      return Flux.fromIterable(snapshot);
    });
  }

  private synchronized int nextFindAfterCall() {
    return ++findAfterCalls;
  }

  private synchronized List<Notification> afterNow(UUID userId, long afterCursor, int limit) {
    return rows.stream()
        .filter(n -> n.isOwnedBy(userId) && n.cursor() > afterCursor)
        .sorted(Comparator.comparingLong(Notification::cursor))
        .limit(limit)
        .map(this::copy)
        .toList();
  }

  /** The caller must not be able to change what is stored by changing what it got back. */
  private Notification copy(Notification n) {
    return Notification.restore(
        n.id(), n.cursor(), n.userId(), n.payload(), n.createdAt(), n.readAt().orElse(null));
  }
}
