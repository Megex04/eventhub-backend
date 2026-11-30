package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayloads;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationPageDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationTypeDto;

/**
 * Domain to the DTOs the contract generates. The payload is the domain's own plain-data form, so
 * what travels is exactly what is stored; {@code readAt} is present only when it was read.
 */
final class NotificationMapper {

  private NotificationMapper() {}

  static NotificationDto toDto(Notification notification) {
    NotificationDto dto =
        new NotificationDto(
            notification.id(),
            notification.cursor(),
            NotificationTypeDto.fromValue(notification.type().name()),
            NotificationPayloads.toData(notification.payload()),
            notification.createdAt());
    notification.readAt().ifPresent(dto::setReadAt);
    return dto;
  }

  static NotificationPageDto toDto(NotificationPage page) {
    return new NotificationPageDto(
        page.content().stream().map(NotificationMapper::toDto).toList(),
        page.page(),
        page.size(),
        page.totalElements(),
        page.totalPages());
  }
}
