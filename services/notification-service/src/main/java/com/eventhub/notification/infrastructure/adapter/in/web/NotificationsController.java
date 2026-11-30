package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.in.GetUnreadCountUseCase;
import com.eventhub.notification.application.port.in.ListNotificationsUseCase;
import com.eventhub.notification.application.port.in.MarkAllReadUseCase;
import com.eventhub.notification.application.port.in.MarkNotificationReadUseCase;
import com.eventhub.notification.infrastructure.adapter.in.web.api.NotificationsApi;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationPageDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.ReadAllResultDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.UnreadCountDto;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * The REST operations of {@code notification-api.yaml}: the request becomes a command for a use
 * case, and what the use case answers becomes a DTO. No rule lives here, and the user is always the
 * one of the token.
 */
@RestController
class NotificationsController implements NotificationsApi {

  private final ListNotificationsUseCase listNotifications;
  private final GetUnreadCountUseCase getUnreadCount;
  private final MarkAllReadUseCase markAllRead;
  private final MarkNotificationReadUseCase markNotificationRead;
  private final CurrentUser currentUser;

  NotificationsController(
      ListNotificationsUseCase listNotifications,
      GetUnreadCountUseCase getUnreadCount,
      MarkAllReadUseCase markAllRead,
      MarkNotificationReadUseCase markNotificationRead,
      CurrentUser currentUser) {
    this.listNotifications = listNotifications;
    this.getUnreadCount = getUnreadCount;
    this.markAllRead = markAllRead;
    this.markNotificationRead = markNotificationRead;
    this.currentUser = currentUser;
  }

  @Override
  public Mono<ResponseEntity<NotificationPageDto>> listNotifications(
      Boolean unread, Integer page, Integer size, ServerWebExchange exchange) {
    return currentUser
        .id()
        .flatMap(user ->
            listNotifications.list(new ListNotificationsUseCase.Query(user, unread, page, size)))
        .map(NotificationMapper::toDto)
        .map(ResponseEntity::ok);
  }

  @Override
  public Mono<ResponseEntity<UnreadCountDto>> getUnreadCount(ServerWebExchange exchange) {
    return currentUser
        .id()
        .flatMap(getUnreadCount::unreadCount)
        .map(count -> ResponseEntity.ok(new UnreadCountDto(count)));
  }

  @Override
  public Mono<ResponseEntity<ReadAllResultDto>> markAllNotificationsRead(
      ServerWebExchange exchange) {
    return currentUser
        .id()
        .flatMap(markAllRead::markAllRead)
        .map(updated -> ResponseEntity.ok(new ReadAllResultDto(updated)));
  }

  @Override
  public Mono<ResponseEntity<NotificationDto>> markNotificationRead(
      UUID notificationId, ServerWebExchange exchange) {
    return currentUser
        .id()
        .flatMap(user -> markNotificationRead.markRead(user, notificationId))
        .map(NotificationMapper::toDto)
        .map(ResponseEntity::ok);
  }
}
