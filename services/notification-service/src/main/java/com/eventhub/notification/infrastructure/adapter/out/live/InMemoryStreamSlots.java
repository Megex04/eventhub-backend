package com.eventhub.notification.infrastructure.adapter.out.live;

import com.eventhub.notification.application.port.in.TooManyStreamsException;
import com.eventhub.notification.application.port.out.StreamSlots;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import reactor.core.publisher.Mono;

/**
 * Counts the open streams of each user inside this instance (the service runs as one instance, see
 * ADR 0011). Taking a slot is atomic per user, so however many opens race, exactly {@code
 * maxPerUser} succeed.
 */
public final class InMemoryStreamSlots implements StreamSlots {

  private final int maxPerUser;
  private final ConcurrentHashMap<UUID, Integer> open = new ConcurrentHashMap<>();

  public InMemoryStreamSlots(int maxPerUser) {
    if (maxPerUser < 1) {
      throw new IllegalArgumentException("maxPerUser must be at least 1");
    }
    this.maxPerUser = maxPerUser;
  }

  /** Taken when subscribed, not when assembled: two subscriptions are two attempts. */
  @Override
  public Mono<Slot> acquire(UUID userId) {
    return Mono.<Slot>defer(
            () -> tryTake(userId) ? Mono.just(new TakenSlot(userId)) : Mono.error(tooMany()))
        // The slot is counted when subscribed and handed over when asked for: a cancel in between
        // drops it, and with no owner nobody would ever give it back.
        .doOnDiscard(Slot.class, Slot::release);
  }

  /** How many slots the user holds right now. */
  public int active(UUID userId) {
    return open.getOrDefault(userId, 0);
  }

  /** How many slots everybody holds right now: 0 once every stream is closed. */
  public int totalActive() {
    return open.values().stream().mapToInt(Integer::intValue).sum();
  }

  private boolean tryTake(UUID userId) {
    boolean[] taken = {false};
    open.compute(
        userId,
        (id, count) -> {
          int current = count == null ? 0 : count;
          if (current >= maxPerUser) {
            return count;
          }
          taken[0] = true;
          return current + 1;
        });
    return taken[0];
  }

  private void give(UUID userId) {
    open.computeIfPresent(userId, (id, count) -> count <= 1 ? null : count - 1);
  }

  private TooManyStreamsException tooMany() {
    return new TooManyStreamsException(maxPerUser);
  }

  private final class TakenSlot implements Slot {

    private final UUID userId;
    private final AtomicBoolean released = new AtomicBoolean();

    private TakenSlot(UUID userId) {
      this.userId = userId;
    }

    @Override
    public void release() {
      if (released.compareAndSet(false, true)) {
        give(userId);
      }
    }
  }
}
