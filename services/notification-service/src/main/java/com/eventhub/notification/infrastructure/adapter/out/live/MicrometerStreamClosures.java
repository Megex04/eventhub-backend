package com.eventhub.notification.infrastructure.adapter.out.live;

import com.eventhub.notification.application.port.out.StreamClosures;
import com.eventhub.notification.application.stream.StreamCloseReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How the streams end, as numbers and as the one log line an operator needs.
 *
 * <p>{@code notification.stream.closed{reason}} counts every closure; the labels are the closed set
 * of {@link StreamCloseReason}, all registered at startup so each one exists at zero. {@code
 * notification.stream.open} is how many streams are open right now.
 *
 * <p>A closure caused by a failure is logged with the reason, the last cursor sent and the
 * <b>class</b> of the exception, and no stack: the message of an exception may hold a fragment of a
 * payload, and logs leave the service.
 */
public final class MicrometerStreamClosures implements StreamClosures {

  static final String CLOSED = "notification.stream.closed";
  static final String OPEN = "notification.stream.open";

  private static final Logger log = LoggerFactory.getLogger(MicrometerStreamClosures.class);

  private final Map<StreamCloseReason, Counter> counters = new EnumMap<>(StreamCloseReason.class);

  public MicrometerStreamClosures(MeterRegistry registry, InMemoryStreamSlots slots) {
    for (StreamCloseReason reason : StreamCloseReason.values()) {
      counters.put(reason, Counter.builder(CLOSED).tag("reason", label(reason)).register(registry));
    }
    Gauge.builder(OPEN, slots, InMemoryStreamSlots::totalActive)
        .description("Streams open on this instance right now")
        .register(registry);
  }

  /** The metric label of a reason: its name in lower case, such as {@code token_expired}. */
  public static String label(StreamCloseReason reason) {
    return reason.name().toLowerCase(Locale.ROOT);
  }

  @Override
  public void closed(Closure closure) {
    counters.get(closure.reason()).increment();
    closure
        .failure()
        .ifPresent(type -> {
          String cursor =
              closure.lastCursor().isPresent()
                  ? Long.toString(closure.lastCursor().getAsLong())
                  : "none";
          if (closure.reason() == StreamCloseReason.ERROR) {
            log.warn(
                "Stream closed by {} after cursor {}: {}",
                label(closure.reason()),
                cursor,
                type.getName());
          } else {
            log.info(
                "Stream closed by {} after cursor {}: {}",
                label(closure.reason()),
                cursor,
                type.getName());
          }
        });
  }
}
