package com.eventhub.notification.application.stream;

/**
 * Why a stream ended. A closed set on purpose: each value becomes a metric label, so a new reason
 * is a deliberate change and never free text.
 */
public enum StreamCloseReason {
  /** The client left, or closed the stream before it was written to. */
  CLIENT_DISCONNECT,
  /** The token of the stream reached its {@code exp}. */
  TOKEN_EXPIRED,
  /** The client could not keep up and its buffer filled. */
  OVERFLOW,
  /** Anything else that ended it: a failed read, an unexpected signal. */
  ERROR,
  /** Nobody subscribed to the events within the limit, so the slot was given back. */
  SUBSCRIBE_TIMEOUT,
  /** The service is stopping: its live source was closed, which is not the client's doing. */
  SHUTDOWN
}
