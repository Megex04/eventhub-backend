package com.eventhub.notification.application.port.out;

import java.util.Optional;
import java.util.UUID;

/**
 * The correlation id of the work being done (an HTTP request, a consumed message): it travels from
 * the caller through the logs. The adapter knows where it is kept; the application only asks.
 */
public interface CorrelationIdProvider {

  /** Empty when the work has no correlation id (nothing set it). */
  Optional<UUID> current();
}
