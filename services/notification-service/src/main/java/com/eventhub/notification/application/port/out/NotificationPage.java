package com.eventhub.notification.application.port.out;

import com.eventhub.notification.domain.Notification;
import java.util.List;

/** One page of a user's notifications and the totals the contract reports. */
public record NotificationPage(List<Notification> content, int page, int size, long totalElements) {

  public NotificationPage {
    content = List.copyOf(content);
  }

  public int totalPages() {
    return (int) ((totalElements + size - 1) / size);
  }
}
