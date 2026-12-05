package com.eventhub.notification.application.port.in;

import com.eventhub.notification.domain.BookingEventMapping.Outcome;
import com.eventhub.notification.domain.Notification;
import java.util.Map;
import reactor.core.publisher.Mono;

/** Turns a booking event into a stored notification and pushes it to the open streams. */
public interface RecordNotificationUseCase {

  /**
   * Idempotent: redelivering the same message neither stores a second notification nor publishes a
   * second time. The failure of an event that notifies but is malformed is an {@code
   * InvalidValueException} signal.
   */
  Mono<Result> record(Command command);

  /**
   * @param messageId {@code messageId} of the envelope
   * @param type {@code type} of the envelope
   * @param data the envelope's {@code data} as plain JDK values
   */
  record Command(String messageId, String type, Map<String, ?> data) {}

  sealed interface Result {

    /** Stored now and published to the open streams. */
    record Recorded(Notification notification) implements Result {}

    /** The user already had it (an at-least-once redelivery): nothing was done. */
    record Duplicate() implements Result {}

    /** An event that does not notify (known or unknown type): nothing was done. */
    record Ignored(String type, Outcome.Reason reason) implements Result {}
  }
}
