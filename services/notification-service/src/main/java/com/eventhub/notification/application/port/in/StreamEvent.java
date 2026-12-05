package com.eventhub.notification.application.port.in;

import com.eventhub.notification.domain.Notification;

/** What travels on a stream: notifications, and heartbeats that keep the connection alive. */
public sealed interface StreamEvent {

  record NotificationEvent(Notification notification) implements StreamEvent {}

  /** Sent when nothing else was: proxies close idle connections and writes detect dead clients. */
  record Heartbeat() implements StreamEvent {}
}
