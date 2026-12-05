package com.eventhub.notification.application.port.in;

import reactor.core.publisher.Flux;

/**
 * A stream that holds a slot. The slot is freed when the events end, fail or are cancelled, and
 * also by {@link #close()}, for a caller that took the stream but never subscribed to it (the
 * client left before the response was written). Closing twice is harmless.
 */
public interface OpenStream {

  /**
   * Ends with completion when the token expires, and with {@link StreamOverflowException} when the
   * client cannot keep up (it reconnects with its last cursor). Subscribe once.
   */
  Flux<StreamEvent> events();

  void close();
}
