package com.eventhub.notification.application.port.out;

import java.util.UUID;
import reactor.core.publisher.Mono;

/** Limits how many streams a user may keep open at once. */
public interface StreamSlots {

  /**
   * Takes a slot for the user.
   *
   * @return the slot, or an error {@code TooManyStreamsException} when the user is at the limit
   */
  Mono<Slot> acquire(UUID userId);

  /** A taken slot. Releasing it twice is harmless: only the first call frees it. */
  interface Slot {

    void release();
  }
}
