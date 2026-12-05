package com.eventhub.notification.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * A stored notification of one user. The cursor is the database's identity value: it orders the
 * user's notifications and is the {@code id} of their SSE event. The only change a notification
 * allows is being read, and it is idempotent.
 */
public final class Notification {

  private final UUID id;
  private final long cursor;
  private final UUID userId;
  private final NotificationPayload payload;
  private final Instant createdAt;
  private Instant readAt;

  private Notification(
      UUID id,
      long cursor,
      UUID userId,
      NotificationPayload payload,
      Instant createdAt,
      Instant readAt) {
    this.id = id;
    this.cursor = cursor;
    this.userId = userId;
    this.payload = payload;
    this.createdAt = createdAt;
    this.readAt = readAt;
  }

  /** Rebuilds a stored notification; {@code readAt} is {@code null} while it is unread. */
  public static Notification restore(
      UUID id,
      long cursor,
      UUID userId,
      NotificationPayload payload,
      Instant createdAt,
      Instant readAt) {
    if (cursor < 1) {
      throw new InvalidValueException("cursor", "cursor must be positive");
    }
    return new Notification(
        Validation.requiredId("id", id),
        cursor,
        Validation.requiredId("userId", userId),
        Validation.required("payload", payload),
        Validation.required("createdAt", createdAt),
        readAt);
  }

  /**
   * Marks it read at the clock's time. Idempotent: when it was already read the original {@code
   * readAt} stays.
   *
   * @return whether this call changed the notification
   */
  public boolean markRead(Clock clock) {
    if (readAt != null) {
      return false;
    }
    // PostgreSQL keeps microseconds: what is read back must equal what was set.
    readAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
    return true;
  }

  /**
   * Like {@link #markRead} for a requester. Somebody else's notification fails exactly as a missing
   * one does, so the caller learns nothing about ids that are not theirs.
   */
  public boolean markReadBy(UUID requesterId, Clock clock) {
    Validation.requiredId("requesterId", requesterId);
    if (!isOwnedBy(requesterId)) {
      throw new NotificationNotFoundException(id);
    }
    return markRead(clock);
  }

  public boolean isOwnedBy(UUID candidate) {
    return userId.equals(candidate);
  }

  public boolean isRead() {
    return readAt != null;
  }

  public UUID id() {
    return id;
  }

  public long cursor() {
    return cursor;
  }

  public UUID userId() {
    return userId;
  }

  public NotificationType type() {
    return payload.type();
  }

  public NotificationPayload payload() {
    return payload;
  }

  public Instant createdAt() {
    return createdAt;
  }

  public Optional<Instant> readAt() {
    return Optional.ofNullable(readAt);
  }
}
