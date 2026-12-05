package com.eventhub.notification.application.port.out;

import com.eventhub.notification.domain.Notification;

/**
 * Where a failure of the live delivery is recorded (log and metric in the adapter). The failure
 * never reaches the caller: the notification is already stored, and the stream that missed it
 * recovers it with {@code Last-Event-ID}.
 */
public interface LiveDeliveryFailures {

  void publishFailed(Notification notification, Throwable error);
}
