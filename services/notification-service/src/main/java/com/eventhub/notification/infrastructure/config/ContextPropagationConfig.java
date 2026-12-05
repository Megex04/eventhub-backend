package com.eventhub.notification.infrastructure.config;

import io.micrometer.context.ContextRegistry;
import org.slf4j.MDC;
import org.springframework.context.annotation.Configuration;

/**
 * Teaches Micrometer's context propagation to copy the correlation id between the Reactor Context
 * (where the web filter and the consumer put it) and the MDC (where the logs read it). Together
 * with {@code spring.reactor.context-propagation=auto}, every operator that runs on any thread sees
 * the MDC of the request it belongs to, and clears it afterwards.
 */
@Configuration(proxyBeanMethods = false)
class ContextPropagationConfig {

  static {
    ContextRegistry.getInstance()
        .registerThreadLocalAccessor(
            MdcCorrelationIdProvider.KEY,
            () -> MDC.get(MdcCorrelationIdProvider.KEY),
            value -> MDC.put(MdcCorrelationIdProvider.KEY, value),
            () -> MDC.remove(MdcCorrelationIdProvider.KEY));
  }
}
