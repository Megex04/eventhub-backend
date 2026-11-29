package com.eventhub.notification.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Tunables of the service. Validated at startup (by what they configure): a bad value stops it. */
@ConfigurationProperties("eventhub.notification")
public record NotificationProperties(@DefaultValue Streams streams) {

  /**
   * @param maxPerUser streams a user may keep open at once (the next one gets a 429)
   * @param resumePageSize notifications read from the database per page when a stream resumes
   * @param liveBufferCapacity notifications a stream holds for a client that is behind
   * @param heartbeatInterval how often a keep-alive comment is sent
   * @param subscribeWithin how long an opened stream waits to be subscribed before giving its slot
   *     back
   * @param retryAfter what a user over the limit is told to wait
   */
  public record Streams(
      @DefaultValue("5") int maxPerUser,
      @DefaultValue("500") int resumePageSize,
      @DefaultValue("1000") int liveBufferCapacity,
      @DefaultValue("20s") Duration heartbeatInterval,
      @DefaultValue("15s") Duration subscribeWithin,
      @DefaultValue("5s") Duration retryAfter) {}
}
