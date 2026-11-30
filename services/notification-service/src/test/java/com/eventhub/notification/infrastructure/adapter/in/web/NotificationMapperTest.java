package com.eventhub.notification.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import com.eventhub.notification.domain.NotificationPayloads;
import com.eventhub.notification.domain.NotificationType;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationPageDto;
import com.eventhub.notification.infrastructure.adapter.in.web.model.NotificationTypeDto;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationMapperTest {

  private static final Instant CREATED = Instant.parse("2026-12-01T10:00:00.123456Z");
  private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
  private static final NotificationPayload PAYLOAD =
      new NotificationPayload.BookingExpired(UUID.randomUUID(), UUID.randomUUID(), CREATED);

  @Test
  void should_map_every_field_when_the_notification_is_unread() {
    UUID id = UUID.randomUUID();
    Notification unread = Notification.restore(id, 42, USER, PAYLOAD, CREATED, null);

    NotificationDto dto = NotificationMapper.toDto(unread);

    assertThat(dto.getId()).isEqualTo(id);
    assertThat(dto.getCursor()).isEqualTo(42L);
    assertThat(dto.getType()).isEqualTo(NotificationTypeDto.BOOKING_EXPIRED);
    assertThat(dto.getPayload()).isEqualTo(NotificationPayloads.toData(PAYLOAD));
    assertThat(dto.getCreatedAt()).isEqualTo(CREATED);
    assertThat(dto.getReadAt()).isNull();
  }

  @Test
  void should_map_the_read_at_when_the_notification_is_read() {
    Instant readAt = CREATED.plusSeconds(60);
    Notification read = Notification.restore(UUID.randomUUID(), 1, USER, PAYLOAD, CREATED, readAt);

    assertThat(NotificationMapper.toDto(read).getReadAt()).isEqualTo(readAt);
  }

  @Test
  void should_have_a_dto_type_of_the_same_name_when_a_notification_type_exists() {
    List<String> domain = Arrays.stream(NotificationType.values()).map(Enum::name).toList();
    List<String> contract = Arrays.stream(NotificationTypeDto.values()).map(Enum::name).toList();

    assertThat(contract).containsExactlyInAnyOrderElementsOf(domain);
  }

  @Test
  void should_map_the_content_and_the_totals_when_a_page_is_mapped() {
    Notification first = Notification.restore(UUID.randomUUID(), 2, USER, PAYLOAD, CREATED, null);
    Notification second = Notification.restore(UUID.randomUUID(), 1, USER, PAYLOAD, CREATED, null);

    NotificationPageDto dto =
        NotificationMapper.toDto(new NotificationPage(List.of(first, second), 1, 2, 5));

    assertThat(dto.getContent()).extracting(NotificationDto::getCursor).containsExactly(2L, 1L);
    assertThat(dto.getPage()).isEqualTo(1);
    assertThat(dto.getSize()).isEqualTo(2);
    assertThat(dto.getTotalElements()).isEqualTo(5L);
    assertThat(dto.getTotalPages()).isEqualTo(3);
  }
}
