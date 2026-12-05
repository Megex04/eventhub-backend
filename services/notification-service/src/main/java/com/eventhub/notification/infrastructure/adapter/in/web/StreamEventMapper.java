package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.in.StreamEvent;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a {@link StreamEvent} looks like on the wire, written here and not by the framework's
 * encoder so that it is exactly what the contract shows. A notification is {@code id: <cursor>},
 * {@code event: notification} and {@code data:} with one line of compact JSON, the same {@code
 * Notification} the REST API answers with, then a blank line. A heartbeat is the comment {@code :
 * keepalive}: it has no {@code id}, so it never moves the one the client resumes from.
 */
@Component
class StreamEventMapper {

  private final JsonMapper json;

  StreamEventMapper(JsonMapper json) {
    this.json = json;
  }

  /** One complete frame, blank line included. */
  String frame(StreamEvent event) {
    return switch (event) {
      case StreamEvent.NotificationEvent notified -> notification(notified);
      case StreamEvent.Heartbeat heartbeat -> comment("keepalive");
    };
  }

  /**
   * Written as soon as the stream is subscribed: it makes the server send the headers at once, so
   * the client knows the stream is open before anything happens to be published.
   */
  String opened() {
    return comment("stream open");
  }

  private String notification(StreamEvent.NotificationEvent notified) {
    String data = json.writeValueAsString(NotificationMapper.toDto(notified.notification()));
    if (data.indexOf('\n') >= 0 || data.indexOf('\r') >= 0) {
      // Compact JSON cannot contain one (they are escaped inside strings): a frame must stay valid.
      throw new IllegalStateException("A notification must be written on one line");
    }
    return "id: "
        + notified.notification().cursor()
        + "\nevent: notification\ndata: "
        + data
        + "\n\n";
  }

  private static String comment(String text) {
    return ": " + text + "\n\n";
  }
}
