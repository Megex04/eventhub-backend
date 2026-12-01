package com.eventhub.notification.application.port.out;

import com.eventhub.notification.application.stream.StreamCloseReason;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Where the end of every stream is recorded (a metric and a log line, in the adapter). Called
 * exactly once per stream.
 *
 * <p>What it carries is deliberately little: the reason, the last cursor that was sent and the
 * <b>class</b> of the failure, if any. Never the failure itself, whose message and stack can hold a
 * fragment of a payload.
 */
public interface StreamClosures {

  void closed(Closure closure);

  /**
   * @param lastCursor the last cursor sent to the client; empty when none was
   * @param failure the class of the exception that ended the stream, when one did
   */
  record Closure(
      StreamCloseReason reason,
      OptionalLong lastCursor,
      Optional<Class<? extends Throwable>> failure) {}
}
