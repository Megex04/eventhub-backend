package com.eventhub.notification.infrastructure.config;

import com.eventhub.notification.application.port.out.CorrelationIdProvider;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * Reads the correlation id from the logging context (MDC). In a reactive pipeline the MDC is filled
 * from the Reactor Context by automatic context propagation, so what is read here is the id of the
 * request or message whose work is running on this thread right now.
 */
public final class MdcCorrelationIdProvider implements CorrelationIdProvider {

  /** MDC key, and Reactor Context key, of the correlation id. */
  public static final String KEY = "correlationId";

  /** Empty when nothing is set or the stored value is not a valid UUID. */
  @Override
  public Optional<UUID> current() {
    String value = MDC.get(KEY);
    if (value == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(value));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
