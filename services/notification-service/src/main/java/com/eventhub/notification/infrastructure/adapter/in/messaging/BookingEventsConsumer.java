package com.eventhub.notification.infrastructure.adapter.in.messaging;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Result;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.infrastructure.adapter.in.messaging.BookingEventsMetrics.Outcome;
import com.eventhub.notification.infrastructure.config.NotificationProperties;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The consumer of the booking events: one queue, four routing keys, {@code concurrency 1} (see ADRs
 * 0009 and 0010). It runs on the thread of the AMQP listener, which is not an event-loop thread,
 * and waits for the reactive use case with {@code block(timeout)}: it is the only class of the
 * service allowed to block (ArchUnit checks it).
 *
 * <p>What becomes of a message:
 *
 * <ul>
 *   <li>applied, a duplicate, or an event that does not notify (a type this service does not know
 *       included): acknowledged, nothing more;
 *   <li>unreadable, invalid, or the use case failed or did not answer: the failure is rethrown, the
 *       binder retries with backoff and, when the attempts run out, dead-letters it;
 *   <li>a major version it does not read: rethrown as well, but the binder does not retry it.
 * </ul>
 *
 * Nothing of the payload is logged, on the happy path or on the failure path: an event carries ids
 * and amounts, and logs leave the service.
 */
@Component
class BookingEventsConsumer {

  private static final Logger log = LoggerFactory.getLogger(BookingEventsConsumer.class);

  private final BookingEventReader reader;
  private final RecordNotificationUseCase useCase;
  private final Duration blockTimeout;
  private final BookingEventsMetrics metrics;
  private final int maxAttempts;

  BookingEventsConsumer(
      JsonMapper json,
      RecordNotificationUseCase useCase,
      NotificationProperties properties,
      BookingEventsMetrics metrics,
      @Value("${spring.cloud.stream.bindings.bookingEvents-in-0.consumer.max-attempts:3}")
          int maxAttempts) {
    this.reader = new BookingEventReader(json);
    this.useCase = useCase;
    this.blockTimeout = properties.messaging().blockTimeout();
    this.metrics = metrics;
    this.maxAttempts = maxAttempts;
  }

  /** The functional binding {@code bookingEvents-in-0}. */
  @Bean
  Consumer<Message<byte[]>> bookingEvents() {
    return message -> handle(message.getPayload(), deliveryAttempt(message));
  }

  /** The binder's retry counts attempts in an {@code AtomicInteger} header. */
  private static int deliveryAttempt(Message<?> message) {
    Object attempt = message.getHeaders().get(IntegrationMessageHeaderAccessor.DELIVERY_ATTEMPT);
    return attempt instanceof AtomicInteger count ? count.get() : 1;
  }

  /**
   * Waits at most the configured timeout; on expiry Reactor throws an {@code IllegalStateException}
   * ("Timeout on blocking read") and cancels the subscription.
   */
  void handle(byte[] body, int attempt) {
    try {
      Command command = reader.read(body);
      Result result = useCase.record(command).block(blockTimeout);
      Outcome outcome = outcomeOf(result);
      metrics.consumed(outcome);
      log.debug("Booking message {} of type {}: {}", command.messageId(), command.type(), outcome);
    } catch (UnsupportedVersionException e) {
      failed(Outcome.POISON, attempt, true, e);
      throw e;
    } catch (PoisonMessageException | InvalidValueException e) {
      failed(Outcome.POISON, attempt, false, e);
      throw e;
    } catch (RuntimeException e) {
      failed(Outcome.FAILED, attempt, false, e);
      throw e;
    }
  }

  private static Outcome outcomeOf(Result result) {
    return switch (result) {
      case Result.Recorded recorded -> Outcome.RECORDED;
      case Result.Duplicate duplicate -> Outcome.DUPLICATE;
      case Result.Ignored ignored -> Outcome.IGNORED;
    };
  }

  /**
   * Counts the failed attempt and says what failed: the outcome, the attempt and the class of the
   * exception, never its message (it could quote the payload) and never the payload itself. The
   * binder dead-letters right after a version failure or after the last attempt.
   */
  private void failed(Outcome outcome, int attempt, boolean notRetried, RuntimeException error) {
    metrics.consumed(outcome);
    boolean lastAttempt = notRetried || attempt >= maxAttempts;
    log.warn(
        "A booking message could not be applied: outcome {}, attempt {} of {}, {}{}",
        outcome,
        attempt,
        maxAttempts,
        error.getClass().getSimpleName(),
        lastAttempt ? ", sent to the dead-letter queue" : ", will be retried");
    if (lastAttempt) {
      metrics.deadLettered();
    }
  }
}
