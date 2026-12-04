package com.eventhub.notification.infrastructure.adapter.out.live;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.eventhub.notification.application.port.out.StreamClosures.Closure;
import com.eventhub.notification.application.stream.StreamCloseReason;
import com.eventhub.notification.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class MicrometerStreamClosuresTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final InMemoryStreamSlots slots = new InMemoryStreamSlots(5);
  private final MicrometerStreamClosures closures = new MicrometerStreamClosures(registry, slots);

  @Test
  void should_count_each_reason_under_its_own_label_when_a_stream_closes() {
    for (StreamCloseReason reason : StreamCloseReason.values()) {
      closures.closed(new Closure(reason, OptionalLong.empty(), Optional.empty()));
      closures.closed(new Closure(reason, OptionalLong.empty(), Optional.empty()));
    }

    for (StreamCloseReason reason : StreamCloseReason.values()) {
      assertThat(
              registry
                  .get("notification.stream.closed")
                  .tag("reason", MicrometerStreamClosures.label(reason))
                  .counter()
                  .count())
          .as("the counter of %s", reason)
          .isEqualTo(2.0);
    }
  }

  @Test
  void should_use_exactly_the_closed_set_of_labels_when_the_reasons_are_listed() {
    Set<String> labels =
        Arrays.stream(StreamCloseReason.values())
            .map(MicrometerStreamClosures::label)
            .collect(Collectors.toSet());

    assertThat(labels)
        .containsExactlyInAnyOrder(
            "client_disconnect",
            "token_expired",
            "overflow",
            "error",
            "subscribe_timeout",
            "shutdown");
  }

  @Test
  void should_export_every_label_at_zero_when_no_stream_has_closed_yet() {
    for (StreamCloseReason reason : StreamCloseReason.values()) {
      assertThat(
              registry
                  .get("notification.stream.closed")
                  .tag("reason", MicrometerStreamClosures.label(reason))
                  .counter()
                  .count())
          .isZero();
    }
  }

  @Test
  void should_report_the_open_streams_when_slots_are_taken_and_released() {
    UUID user = UUID.randomUUID();
    var first = slots.acquire(user).block();
    slots.acquire(user).block();

    assertThat(registry.get("notification.stream.open").gauge().value()).isEqualTo(2.0);

    first.release();

    assertThat(registry.get("notification.stream.open").gauge().value()).isEqualTo(1.0);
  }

  @Test
  void should_log_the_reason_the_cursor_and_the_class_and_no_stack_when_a_stream_fails() {
    try (LogCapture log = LogCapture.of(MicrometerStreamClosures.class)) {
      closures.closed(
          new Closure(
              StreamCloseReason.ERROR,
              OptionalLong.of(1234),
              Optional.of(IllegalStateException.class)));

      assertThat(log.events())
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                .contains("error")
                .contains("1234")
                .contains("java.lang.IllegalStateException");
            assertThat(event.getThrowableProxy()).isNull();
          });
    }
  }

  @Test
  void should_not_log_when_a_stream_closes_without_a_failure() {
    try (LogCapture log = LogCapture.of(MicrometerStreamClosures.class)) {
      closures.closed(
          new Closure(StreamCloseReason.CLIENT_DISCONNECT, OptionalLong.of(7), Optional.empty()));

      assertThat(log.events()).isEmpty();
    }
  }
}
