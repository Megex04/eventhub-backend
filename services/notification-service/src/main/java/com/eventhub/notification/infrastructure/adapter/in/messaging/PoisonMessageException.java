package com.eventhub.notification.infrastructure.adapter.in.messaging;

/**
 * A message that cannot be read: it is not JSON, or its envelope is incomplete. It is retried like
 * any other failure and then dead-lettered (a redeployed producer or consumer may fix it). The
 * message names what is wrong, never a fragment of the payload, and it carries no cause: the
 * exceptions of the JSON parser quote the text they choked on, and exception messages end up in
 * logs and in the headers of the dead-letter queue.
 */
public class PoisonMessageException extends RuntimeException {

  public PoisonMessageException(String message) {
    super(message);
  }
}
