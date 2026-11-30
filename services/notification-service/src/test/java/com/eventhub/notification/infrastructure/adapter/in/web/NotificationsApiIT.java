package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.CONTRACT;
import static com.eventhub.notification.support.Conformance.conforms;
import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patch;
import static com.eventhub.notification.support.Http.post;
import static com.eventhub.notification.support.Http.readUri;
import static com.eventhub.notification.support.NotificationFixtures.seed;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.WebTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/** The four REST operations of the contract, over HTTP and against real data. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class NotificationsApiIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  // ---- listing ----

  @Test
  void should_list_the_newest_first_by_descending_cursor_when_the_user_has_several() {
    UUID user = UUID.randomUUID();
    Notification first = seed(repository, user, "m-1", T0);
    Notification second = seed(repository, user, "m-2", T0.plusSeconds(1));
    Notification third = seed(repository, user, "m-3", T0.plusSeconds(2));

    get(client, user, API)
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(3)
        .jsonPath("$.content[0].id")
        .isEqualTo(third.id().toString())
        .jsonPath("$.content[1].id")
        .isEqualTo(second.id().toString())
        .jsonPath("$.content[2].id")
        .isEqualTo(first.id().toString())
        .jsonPath("$.content[0].cursor")
        .isEqualTo(third.cursor())
        .jsonPath("$.content[2].cursor")
        .isEqualTo(first.cursor());
    assertThat(third.cursor()).isGreaterThan(second.cursor()).isGreaterThan(first.cursor());
  }

  @Test
  void should_keep_the_descending_order_across_pages_when_the_list_is_paged() {
    UUID user = UUID.randomUUID();
    Notification first = seed(repository, user, "m-1", T0);
    Notification second = seed(repository, user, "m-2", T0);
    Notification third = seed(repository, user, "m-3", T0);

    get(client, user, API + "?page=0&size=2")
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(third.id().toString())
        .jsonPath("$.content[1].id")
        .isEqualTo(second.id().toString())
        .jsonPath("$.page")
        .isEqualTo(0)
        .jsonPath("$.size")
        .isEqualTo(2)
        .jsonPath("$.totalElements")
        .isEqualTo(3)
        .jsonPath("$.totalPages")
        .isEqualTo(2);
    get(client, user, API + "?page=1&size=2")
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].id")
        .isEqualTo(first.id().toString());
  }

  @Test
  void should_use_the_page_and_size_the_contract_declares_when_none_is_given() {
    UUID user = UUID.randomUUID();
    seed(repository, user, "m-1", T0);
    String page = CONTRACT.parameterDefault("GET", API, "page");
    String size = CONTRACT.parameterDefault("GET", API, "size");

    get(client, user, API)
        .expectBody()
        .jsonPath("$.page")
        .isEqualTo(Integer.parseInt(page))
        .jsonPath("$.size")
        .isEqualTo(Integer.parseInt(size));
    assertThat(page).isEqualTo("0");
    assertThat(size).isEqualTo("20");
  }

  @Test
  void should_list_only_the_unread_when_asked() {
    UUID user = UUID.randomUUID();
    Notification read = seed(repository, user, "m-1", T0);
    Notification unread = seed(repository, user, "m-2", T0);
    patch(client, user, readUri(read.id())).expectStatus().isOk();

    get(client, user, API + "?unread=true")
        .expectBody()
        .jsonPath("$.totalElements")
        .isEqualTo(1)
        .jsonPath("$.content[0].id")
        .isEqualTo(unread.id().toString());
  }

  @Test
  void should_answer_an_empty_page_when_the_user_has_no_notifications() {
    get(client, UUID.randomUUID(), API)
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(0)
        .jsonPath("$.totalElements")
        .isEqualTo(0)
        .jsonPath("$.totalPages")
        .isEqualTo(0);
  }

  // ---- counting and marking ----

  @Test
  void should_count_only_the_unread_when_asked_for_the_counter() {
    UUID user = UUID.randomUUID();
    Notification first = seed(repository, user, "m-1", T0);
    seed(repository, user, "m-2", T0);
    patch(client, user, readUri(first.id())).expectStatus().isOk();

    get(client, user, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(1);
  }

  @Test
  void should_mark_it_read_and_keep_the_first_read_at_when_it_is_marked_twice() {
    UUID user = UUID.randomUUID();
    Notification notification = seed(repository, user, "m-1", T0);

    String first = markRead(user, notification);
    String second = markRead(user, notification);

    assertThat(readAtOf(first)).isNotBlank();
    assertThat(readAtOf(second)).isEqualTo(readAtOf(first));
  }

  private String markRead(UUID user, Notification notification) {
    return patch(client, user, readUri(notification.id()))
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .returnResult()
        .getResponseBody();
  }

  @Test
  void should_not_show_a_read_at_when_the_notification_is_unread() {
    UUID user = UUID.randomUUID();
    seed(repository, user, "m-1", T0);

    get(client, user, API).expectBody().jsonPath("$.content[0].readAt").doesNotExist();
  }

  @Test
  void should_answer_how_many_changed_when_everything_is_marked_read() {
    UUID user = UUID.randomUUID();
    seed(repository, user, "m-1", T0);
    seed(repository, user, "m-2", T0);
    Notification already = seed(repository, user, "m-3", T0);
    patch(client, user, readUri(already.id())).expectStatus().isOk();

    post(client, user, API + "/read-all").expectBody().jsonPath("$.updated").isEqualTo(2);
    post(client, user, API + "/read-all").expectBody().jsonPath("$.updated").isEqualTo(0);
    get(client, user, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(0);
  }

  // ---- timestamps ----

  @Test
  void should_keep_the_microseconds_of_created_at_when_the_notification_is_read_back() {
    UUID user = UUID.randomUUID();
    Instant withMicros = Instant.parse("2026-12-01T10:00:00.123456Z");
    seed(repository, user, "m-1", withMicros);

    get(client, user, API)
        .expectBody()
        .jsonPath("$.content[0].createdAt")
        .isEqualTo("2026-12-01T10:00:00.123456Z");
  }

  @Test
  void should_answer_the_same_instant_when_the_microseconds_end_in_zeros() {
    UUID user = UUID.randomUUID();
    Instant trailingZeros = Instant.parse("2026-12-01T10:00:00.100000Z");
    seed(repository, user, "m-1", trailingZeros);

    get(client, user, API)
        .expectBody()
        .jsonPath("$.content[0].createdAt")
        .value(String.class, text -> assertThat(Instant.parse(text)).isEqualTo(trailingZeros));
  }

  @Test
  void should_write_the_dates_in_utc_with_a_z_when_they_are_answered() {
    UUID user = UUID.randomUUID();
    Notification notification = seed(repository, user, "m-1", T0);
    patch(client, user, readUri(notification.id())).expectStatus().isOk();

    get(client, user, API)
        .expectBody()
        .jsonPath("$.content[0].createdAt")
        .value(String.class, text -> assertThat(text).endsWith("Z"))
        .jsonPath("$.content[0].readAt")
        .value(String.class, text -> assertThat(text).matches("\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z"));
  }

  // ---- what is answered conforms to the contract ----

  @Test
  void should_conform_to_the_contract_when_the_four_operations_succeed() {
    UUID user = UUID.randomUUID();
    Notification notification = seed(repository, user, "m-1", T0);
    seed(repository, user, "m-2", T0);

    conforms(get(client, user, API), 200);
    conforms(get(client, user, API + "/unread-count"), 200);
    conforms(patch(client, user, readUri(notification.id())), 200);
    conforms(post(client, user, API + "/read-all"), 200);
  }

  /** The read at that was answered: the text after {@code "readAt":}. */
  private static String readAtOf(String json) {
    int start = json.indexOf("\"readAt\":\"") + "\"readAt\":\"".length();
    return json.substring(start, json.indexOf('"', start));
  }
}
