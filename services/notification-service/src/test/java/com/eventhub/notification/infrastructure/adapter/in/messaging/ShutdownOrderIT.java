package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import io.r2dbc.pool.ConnectionPool;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;

/**
 * The order in which the service stops, read from the real beans of the running context: consumer,
 * streams, web server, connection pool. A higher phase stops first. If the streams stopped after
 * the web server, its graceful shutdown would wait for them until the timeout.
 */
class ShutdownOrderIT extends BrokerIT {

  @Autowired private ApplicationContext context;

  private int phaseOf(String bean) {
    return context.getBean(bean, SmartLifecycle.class).getPhase();
  }

  @Test
  void should_stop_the_consumer_before_the_streams_when_the_service_shuts_down() {
    assertThat(phaseOf("consumerShutdown")).isGreaterThan(phaseOf("streamsShutdown"));
  }

  @Test
  void should_stop_the_streams_before_the_web_server_waits_for_requests_when_it_shuts_down() {
    assertThat(phaseOf("streamsShutdown")).isGreaterThan(phaseOf("webServerGracefulShutdown"));
  }

  @Test
  void should_stop_the_consumer_before_the_web_server_stops_when_the_service_shuts_down() {
    assertThat(phaseOf("consumerShutdown")).isGreaterThan(phaseOf("webServerStartStop"));
  }

  @Test
  void should_close_the_connection_pool_after_every_lifecycle_when_the_context_closes() {
    // A pool that is not a lifecycle is destroyed when the context closes, after all of them stop.
    assertThat(context.getBeansOfType(ConnectionPool.class)).hasSize(1);
    assertThat(context.getBeansOfType(ConnectionPool.class).values())
        .noneMatch(pool -> pool instanceof SmartLifecycle);
  }
}
