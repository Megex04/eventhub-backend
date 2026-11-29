package com.eventhub.notification.application.port.in;

import java.time.Instant;
import java.util.OptionalLong;
import java.util.UUID;
import reactor.core.publisher.Mono;

/**
 * The resumable live stream of one user's notifications.
 *
 * <p>Opening is a {@link Mono} on purpose: the user's slot is taken <b>before</b> the stream
 * exists, so a user over the limit fails with {@link TooManyStreamsException} while the caller can
 * still answer 429 instead of 200. Only after the Mono succeeds is there a stream to send.
 */
public interface StreamNotificationsUseCase {

  /**
   * @throws TooManyStreamsException (as a signal) when the user already has the maximum open
   * @throws com.eventhub.notification.domain.InvalidValueException (as a signal) when {@code
   *     lastEventId} is negative
   */
  Mono<OpenStream> open(Command command);

  /**
   * @param lastEventId the client's {@code Last-Event-ID}: when present, what was missed since is
   *     replayed first; when absent only new notifications are sent. A value beyond the newest
   *     cursor is not an error: nothing is replayed and the stream is live-only.
   * @param tokenExpiresAt when the client's token expires: the stream ends then
   */
  record Command(UUID userId, OptionalLong lastEventId, Instant tokenExpiresAt) {}
}
