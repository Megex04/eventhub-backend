package com.eventhub.notification.infrastructure.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.PersistenceTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.test.StepVerifier;

/** What the Flyway migration promises, checked against the real catalog of the database. */
@PersistenceTest
class NotificationSchemaIT {

  @Autowired private DatabaseClient client;

  @BeforeEach
  void emptyTable() {
    client.sql("TRUNCATE notification RESTART IDENTITY").then().block();
  }

  @Test
  void should_refuse_a_cursor_given_by_the_application_when_the_column_is_generated_always() {
    StepVerifier.create(
            insert(
                "INSERT INTO notification (cursor, id, user_id, type, payload, source_message_id,"
                    + " created_at) VALUES (99, $1, $2, 'BOOKING_EXPIRED', '{}'::jsonb, 'm', now())"))
        .expectErrorSatisfies(
            error -> assertThat(error.getMessage()).containsIgnoringCase("cursor"))
        .verify();
  }

  @Test
  void should_assign_increasing_cursors_when_rows_are_inserted_without_one() {
    insertRow("m-1");
    insertRow("m-2");

    List<Long> cursors =
        client
            .sql("SELECT cursor FROM notification ORDER BY cursor")
            .map(row -> row.get("cursor", Long.class))
            .all()
            .collectList()
            .block();

    assertThat(cursors).hasSize(2).isSorted();
    assertThat(cursors.get(0)).isLessThan(cursors.get(1));
  }

  @Test
  void should_store_a_type_the_application_does_not_know_yet_when_there_is_no_check() {
    StepVerifier.create(
            insert(
                "INSERT INTO notification (id, user_id, type, payload, source_message_id,"
                    + " created_at) VALUES ($1, $2, 'A_TYPE_FROM_THE_FUTURE', '{}'::jsonb, 'm', now())"))
        .expectNextCount(1)
        .verifyComplete();
  }

  @Test
  void should_refuse_the_same_source_message_for_the_same_user_when_it_is_inserted_twice() {
    UUID user = UUID.randomUUID();
    insertRowFor(user, "same");

    StepVerifier.create(
            client
                .sql(
                    "INSERT INTO notification (id, user_id, type, payload, source_message_id,"
                        + " created_at) VALUES ($1, $2, 'BOOKING_EXPIRED', '{}'::jsonb, 'same',"
                        + " now())")
                .bind(0, UUID.randomUUID())
                .bind(1, user)
                .fetch()
                .rowsUpdated())
        .expectErrorSatisfies(
            error -> assertThat(error.getMessage()).contains("uq_notification_user_source"))
        .verify();
  }

  @Test
  void should_allow_the_same_source_message_for_another_user_when_the_key_includes_the_user() {
    insertRowFor(UUID.randomUUID(), "same");

    insertRowFor(UUID.randomUUID(), "same");

    assertThat(
            client
                .sql("SELECT count(*) AS n FROM notification")
                .map(r -> r.get("n", Long.class))
                .one()
                .block())
        .isEqualTo(2);
  }

  @Test
  void should_have_the_cursor_descending_index_for_the_user_when_the_schema_is_migrated() {
    String definition = indexDefinition("idx_notification_user_cursor");

    assertThat(definition).contains("(user_id, cursor DESC)").doesNotContain("WHERE");
  }

  @Test
  void should_have_a_partial_index_over_the_unread_rows_when_the_schema_is_migrated() {
    String definition = indexDefinition("idx_notification_user_unread");

    assertThat(definition).contains("(user_id, cursor DESC)").contains("WHERE (read_at IS NULL)");
  }

  @Test
  void should_have_no_check_constraint_on_the_type_when_the_schema_is_migrated() {
    Long checks =
        client
            .sql(
                "SELECT count(*) AS n FROM pg_constraint WHERE conrelid = 'notification'::regclass"
                    + " AND contype = 'c'")
            .map(row -> row.get("n", Long.class))
            .one()
            .block();

    assertThat(checks).isZero();
  }

  private String indexDefinition(String name) {
    return client
        .sql("SELECT indexdef FROM pg_indexes WHERE tablename = 'notification' AND indexname = $1")
        .bind(0, name)
        .map(row -> row.get("indexdef", String.class))
        .one()
        .block();
  }

  private void insertRow(String messageId) {
    insertRowFor(UUID.randomUUID(), messageId);
  }

  private void insertRowFor(UUID user, String messageId) {
    client
        .sql(
            "INSERT INTO notification (id, user_id, type, payload, source_message_id, created_at)"
                + " VALUES ($1, $2, 'BOOKING_EXPIRED', '{}'::jsonb, $3, now())")
        .bind(0, UUID.randomUUID())
        .bind(1, user)
        .bind(2, messageId)
        .fetch()
        .rowsUpdated()
        .block();
  }

  private reactor.core.publisher.Mono<Long> insert(String sql) {
    return client
        .sql(sql)
        .bind(0, UUID.randomUUID())
        .bind(1, UUID.randomUUID())
        .fetch()
        .rowsUpdated();
  }
}
