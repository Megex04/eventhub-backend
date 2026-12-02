package com.eventhub.notification.infrastructure.adapter.in.messaging;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.infrastructure.config.NotificationProperties;
import java.time.Duration;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The consumer of the booking events: one queue, four routing keys, {@code concurrency 1} (see ADRs
 * 0009 and 0010). It runs on the thread of the AMQP listener, which is not an event-loop thread,
 * and waits for the reactive use case with {@code block(timeout)}: it is the only class of the
 * service allowed to block (ArchUnit checks it). A failure, including the timeout, is rethrown so
 * that the binder retries and, when the attempts run out, dead-letters the message; the use case is
 * idempotent, so a retry after a timeout whose insert did commit is a harmless duplicate.
 */
@Component
class BookingEventsConsumer {

  private static final Logger log = LoggerFactory.getLogger(BookingEventsConsumer.class);

  private final BookingEventReader reader;
  private final RecordNotificationUseCase useCase;
  private final Duration blockTimeout;

  BookingEventsConsumer(
      JsonMapper json, RecordNotificationUseCase useCase, NotificationProperties properties) {
    this.reader = new BookingEventReader(json);
    this.useCase = useCase;
    this.blockTimeout = properties.messaging().blockTimeout();
  }

  /** The functional binding {@code bookingEvents-in-0}. */
  @Bean
  Consumer<Message<byte[]>> bookingEvents() {
    return message -> handle(message.getPayload());
  }

  /**
   * Waits at most the configured timeout; on expiry Reactor throws an {@code IllegalStateException}
   * ("Timeout on blocking read") and cancels the subscription.
   */
  void handle(byte[] body) {
    Command command = reader.read(body);
    Result result = useCase.record(command).block(blockTimeout);
    log.debug(
        "Booking event {} of type {}: {}", command.messageId(), command.type(), outcome(result));
  }

  private static String outcome(Result result) {
    return switch (result) {
      case Result.Recorded recorded -> "recorded, cursor " + recorded.notification().cursor();
      case Result.Duplicate duplicate -> "duplicate, ignored";
      case Result.Ignored ignored -> "ignored, " + ignored.reason();
      case null -> "no result";
    };
  }
}
