package com.eventhub.notification.application.port.in;

/** The user already has the maximum number of streams open (maps to HTTP 429). */
public final class TooManyStreamsException extends RuntimeException {

  private final int limit;

  public TooManyStreamsException(int limit) {
    super("The user already has %d streams open".formatted(limit));
    this.limit = limit;
  }

  public int limit() {
    return limit;
  }
}
