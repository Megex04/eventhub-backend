package com.eventhub.notification.infrastructure.adapter.out.persistence;

import com.eventhub.notification.application.port.out.NotificationPage;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.NewNotification;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.domain.NotificationPayload;
import com.eventhub.notification.domain.NotificationPayloads;
import com.eventhub.notification.domain.NotificationType;
import io.r2dbc.spi.Readable;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * PostgreSQL storage over R2DBC. Every operation is one statement (autocommit), and none holds a
 * connection beyond its own statement: a stream that replays page after page takes a connection for
 * each page and gives it back before the client has consumed it, so open streams never starve the
 * pool.
 *
 * <p>The payload is bound as text and cast with {@code $n::jsonb}, and read back as {@code
 * payload::text}: no driver-specific JSON type leaks out, and the JSON goes through plain data (see
 * {@link NotificationPayloads}) so amounts stay exact strings.
 */
public class R2dbcNotificationRepository implements NotificationRepository {

  private static final String COLUMNS =
      "cursor, id, user_id, type, payload::text AS payload, created_at, read_at";
  private static final TypeReference<Map<String, Object>> DATA = new TypeReference<>() {};

  private final DatabaseClient client;
  private final JsonMapper json;

  public R2dbcNotificationRepository(DatabaseClient client, JsonMapper json) {
    this.client = client;
    this.json = json;
  }

  @Override
  public Mono<Notification> insertIfAbsent(NewNotification draft) {
    return Mono.defer(() ->
        client
            .sql(
                "INSERT INTO notification"
                    + " (id, user_id, type, payload, source_message_id, created_at)"
                    + " VALUES ($1, $2, $3, $4::jsonb, $5, $6)"
                    + " ON CONFLICT (user_id, source_message_id) DO NOTHING"
                    + " RETURNING "
                    + COLUMNS)
            .bind(0, draft.id())
            .bind(1, draft.userId())
            .bind(2, draft.type().name())
            .bind(3, write(draft.payload()))
            .bind(4, draft.sourceMessageId())
            .bind(5, draft.createdAt())
            .map(this::toNotification)
            .one());
  }

  @Override
  public Mono<Notification> findById(UUID id) {
    return client
        .sql("SELECT " + COLUMNS + " FROM notification WHERE id = $1")
        .bind(0, id)
        .map(this::toNotification)
        .one();
  }

  /**
   * {@code COALESCE} keeps the first {@code readAt}; the {@code user_id} test makes a foreign id
   * miss.
   */
  @Override
  public Mono<Notification> markRead(UUID userId, UUID id, Instant readAt) {
    return client
        .sql(
            "UPDATE notification SET read_at = COALESCE(read_at, $3)"
                + " WHERE id = $1 AND user_id = $2 RETURNING "
                + COLUMNS)
        .bind(0, id)
        .bind(1, userId)
        .bind(2, readAt)
        .map(this::toNotification)
        .one();
  }

  /** One statement for the whole user: concurrent calls split the rows and count each once. */
  @Override
  public Mono<Long> markAllRead(UUID userId, Instant readAt) {
    return client
        .sql("UPDATE notification SET read_at = $2 WHERE user_id = $1 AND read_at IS NULL")
        .bind(0, userId)
        .bind(1, readAt)
        .fetch()
        .rowsUpdated();
  }

  @Override
  public Mono<Long> countUnread(UUID userId) {
    return client
        .sql("SELECT count(*) AS total FROM notification WHERE user_id = $1 AND read_at IS NULL")
        .bind(0, userId)
        .map(row -> row.get("total", Long.class))
        .one();
  }

  /**
   * {@code OFFSET} pagination because the contract is page-numbered (ADR 0009). The order is {@code
   * cursor DESC}, unique per row, so it is deterministic; two statements, so the total can differ
   * by what arrives between them.
   */
  @Override
  public Mono<NotificationPage> findPage(UUID userId, boolean unreadOnly, int page, int size) {
    String filter = unreadOnly ? " AND read_at IS NULL" : "";
    Mono<List<Notification>> content =
        client
            .sql(
                "SELECT "
                    + COLUMNS
                    + " FROM notification WHERE user_id = $1"
                    + filter
                    + " ORDER BY cursor DESC LIMIT $2 OFFSET $3")
            .bind(0, userId)
            .bind(1, size)
            .bind(2, Math.multiplyExact((long) page, size))
            .map(this::toNotification)
            .all()
            .collectList();
    Mono<Long> total =
        client
            .sql("SELECT count(*) AS total FROM notification WHERE user_id = $1" + filter)
            .bind(0, userId)
            .map(row -> row.get("total", Long.class))
            .one();
    return Mono.zip(content, total)
        .map(both -> new NotificationPage(both.getT1(), page, size, both.getT2()));
  }

  @Override
  public Flux<Notification> findAfter(UUID userId, long afterCursor, int limit) {
    return client
        .sql(
            "SELECT "
                + COLUMNS
                + " FROM notification WHERE user_id = $1 AND cursor > $2"
                + " ORDER BY cursor ASC LIMIT $3")
        .bind(0, userId)
        .bind(1, afterCursor)
        .bind(2, limit)
        .map(this::toNotification)
        .all();
  }

  // ---- row <-> domain ----

  private Notification toNotification(Readable row) {
    UUID id = row.get("id", UUID.class);
    try {
      NotificationType type = NotificationType.valueOf(row.get("type", String.class));
      NotificationPayload payload =
          NotificationPayloads.fromData(
              type, json.readValue(row.get("payload", String.class), DATA));
      return Notification.restore(
          id,
          row.get("cursor", Long.class),
          row.get("user_id", UUID.class),
          payload,
          row.get("created_at", Instant.class),
          row.get("read_at", Instant.class));
    } catch (IllegalArgumentException | JacksonException e) {
      throw new IllegalStateException("The stored notification " + id + " cannot be read", e);
    }
  }

  private String write(NotificationPayload payload) {
    return json.writeValueAsString(NotificationPayloads.toData(payload));
  }
}
