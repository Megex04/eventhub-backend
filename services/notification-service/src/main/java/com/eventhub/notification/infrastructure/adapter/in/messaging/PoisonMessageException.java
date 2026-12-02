package com.eventhub.notification.infrastructure.adapter.in.messaging;

/**
 * A message that can never be applied, however many times it is delivered: it is not JSON, its
 * envelope is incomplete or it comes in a version this service does not read. The message carries
 * what is wrong, never a fragment of the payload.
 */
public class PoisonMessageException extends RuntimeException {

  public PoisonMessageException(String message) {
    super(message);
  }

  public PoisonMessageException(String message, Throwable cause) {
    super(message, cause);
  }
}
