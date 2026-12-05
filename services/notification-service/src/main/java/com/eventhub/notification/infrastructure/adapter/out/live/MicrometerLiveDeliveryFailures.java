package com.eventhub.notification.infrastructure.adapter.out.live;

import com.eventhub.notification.application.port.out.LiveDeliveryFailures;
import com.eventhub.notification.domain.Notification;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A notification that was stored but could not be pushed to the open streams. The failure never
 * reaches the caller (the stream that missed it recovers it with {@code Last-Event-ID}); it is
 * counted, and logged with the id, the cursor, the type and the <b>class</b> of the exception. The
 * message and the stack are left out on purpose: they can hold a fragment of the payload.
 */
public final class MicrometerLiveDeliveryFailures implements LiveDeliveryFailures {

  private static final Logger log = LoggerFactory.getLogger(MicrometerLiveDeliveryFailures.class);

  private final Counter failed;

  public MicrometerLiveDeliveryFailures(MeterRegistry registry) {
    this.failed =
        Counter.builder("notification.live.delivery.failed")
            .description("Notifications stored but not delivered to the open streams")
            .register(registry);
  }

  @Override
  public void publishFailed(Notification notification, Throwable error) {
    failed.increment();
    log.warn(
        "Live delivery failed for notification {} (cursor {}, type {}): {}",
        notification.id(),
        notification.cursor(),
        notification.type(),
        error.getClass().getName());
  }
}
