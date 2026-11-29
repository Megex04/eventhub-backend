package com.eventhub.notification.application.service;

import java.time.Duration;

/**
 * Tunables of the stream, bound from configuration by the infrastructure.
 *
 * @param resumePageSize how many missed notifications are read from the database at a time
 * @param liveBufferCapacity notifications held per stream while it replays or the client is slow;
 *     beyond it the stream is closed
 * @param heartbeatInterval how often a heartbeat is sent
 */
public record StreamPolicy(int resumePageSize, int liveBufferCapacity, Duration heartbeatInterval) {

  public StreamPolicy {
    if (resumePageSize < 1) {
      throw new IllegalArgumentException("resumePageSize must be at least 1");
    }
    if (liveBufferCapacity < 1) {
      throw new IllegalArgumentException("liveBufferCapacity must be at least 1");
    }
    if (heartbeatInterval == null || heartbeatInterval.isZero() || heartbeatInterval.isNegative()) {
      throw new IllegalArgumentException("heartbeatInterval must be positive");
    }
  }
}
