package com.eventhub.notification.infrastructure.adapter.in.messaging;

/**
 * The envelope is well formed but comes in a major version this service does not read. Retrying
 * cannot fix it (only a deployment can), so the binder is told not to: the message goes to the
 * dead-letter queue on the first attempt ({@code retryable-exceptions} in {@code application.yml}).
 * It is deliberately not a {@link PoisonMessageException}: that one is retried.
 */
public class UnsupportedVersionException extends RuntimeException {

  public UnsupportedVersionException(String type, int version) {
    super("Unsupported version %d of %s".formatted(version, type));
  }
}
