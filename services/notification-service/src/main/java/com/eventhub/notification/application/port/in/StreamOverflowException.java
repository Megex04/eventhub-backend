package com.eventhub.notification.application.port.in;

/**
 * The client did not consume fast enough and its buffer filled up. The stream is closed rather than
 * dropping notifications silently: the client reconnects with its last cursor and the database
 * gives it what it missed.
 */
public final class StreamOverflowException extends RuntimeException {

  public StreamOverflowException(int capacity) {
    super(
        "Live buffer of %d notifications overflowed; reconnect with Last-Event-ID"
            .formatted(capacity));
  }
}
