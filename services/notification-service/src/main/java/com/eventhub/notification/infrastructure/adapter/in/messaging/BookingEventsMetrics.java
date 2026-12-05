package com.eventhub.notification.infrastructure.adapter.in.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * What became of each delivery attempt of a booking message. {@code notification.messages.consumed}
 * has one counter per outcome, all registered at zero so that a dashboard sees them before the
 * first message: {@code recorded}, {@code duplicate} and {@code ignored} are the successes; {@code
 * poison} is a message that cannot be read or is invalid, {@code failed} one that could not be
 * applied (the use case failed or did not answer in time). Every attempt counts, so a message that
 * is retried five times adds five. {@code notification.messages.dead.lettered} counts the messages
 * sent to the dead-letter queue.
 */
@Component
class BookingEventsMetrics {

  /** The closed set of outcomes; the tag value is the lower-case name. */
  enum Outcome {
    RECORDED,
    DUPLICATE,
    IGNORED,
    POISON,
    FAILED;

    String label() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  private final Map<Outcome, Counter> consumed = new EnumMap<>(Outcome.class);
  private final Counter deadLettered;

  BookingEventsMetrics(MeterRegistry registry) {
    for (Outcome outcome : Outcome.values()) {
      consumed.put(
          outcome,
          Counter.builder("notification.messages.consumed")
              .tag("outcome", outcome.label())
              .description("Delivery attempts of booking messages, by outcome")
              .register(registry));
    }
    deadLettered =
        Counter.builder("notification.messages.dead.lettered")
            .description("Booking messages sent to the dead-letter queue")
            .register(registry);
  }

  void consumed(Outcome outcome) {
    consumed.get(outcome).increment();
  }

  void deadLettered() {
    deadLettered.increment();
  }
}
