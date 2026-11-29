package com.eventhub.notification.application.service;

import java.time.Duration;

/**
 * Tunables of the stream, bound from configuration by the infrastructure.
 *
 * @param resumePageSize how many missed notifications are read from the database at a time
 * @param liveBufferCapacity notifications held per stream while it replays or the client is slow;
 *     beyond it the stream is closed
 * @param heartbeatInterval how often a heartbeat is sent
 * @param subscribeWithin how long an opened stream may wait for its consumer to subscribe before
 *     its slot is given back: a response that was never written would otherwise hold the slot for
 *     good
 * @param retryAfter what a user over the limit is told to wait before opening another stream
 */
public record StreamPolicy(
    int resumePageSize,
    int liveBufferCapacity,
    Duration heartbeatInterval,
    Duration subscribeWithin,
    Duration retryAfter) {

  public static final Duration DEFAULT_SUBSCRIBE_WITHIN = Duration.ofSeconds(15);
  public static final Duration DEFAULT_RETRY_AFTER = Duration.ofSeconds(5);

  public StreamPolicy {
    if (resumePageSize < 1) {
      throw new IllegalArgumentException("resumePageSize must be at least 1");
    }
    if (liveBufferCapacity < 1) {
      throw new IllegalArgumentException("liveBufferCapacity must be at least 1");
    }
    requirePositive("heartbeatInterval", heartbeatInterval);
    requirePositive("subscribeWithin", subscribeWithin);
    if (retryAfter == null || retryAfter.compareTo(Duration.ofSeconds(1)) < 0) {
      // The contract defines Retry-After as whole seconds, at least 1.
      throw new IllegalArgumentException("retryAfter must be at least one second");
    }
  }

  /**
   * The three values that matter most, with the default {@code subscribeWithin} and {@code
   * retryAfter}.
   */
  public StreamPolicy(int resumePageSize, int liveBufferCapacity, Duration heartbeatInterval) {
    this(
        resumePageSize,
        liveBufferCapacity,
        heartbeatInterval,
        DEFAULT_SUBSCRIBE_WITHIN,
        DEFAULT_RETRY_AFTER);
  }

  /**
   * {@code retryAfter} in whole seconds, rounded up: rounding down would send the client back
   * before the time it was asked to wait.
   */
  public long retryAfterSeconds() {
    long seconds = retryAfter.toSeconds();
    return retryAfter.minusSeconds(seconds).isZero() ? seconds : seconds + 1;
  }

  private static void requirePositive(String name, Duration value) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
  }
}
