package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patch;
import static com.eventhub.notification.support.Http.post;
import static com.eventhub.notification.support.Http.readUri;
import static com.eventhub.notification.support.NotificationFixtures.seed;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.WebTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Two users with mixed data, over HTTP, in every operation. Both own a notification from the very
 * same source message (a booking event reaches each user it concerns), so the only thing telling
 * the rows apart is the user: a query that filtered by the message would mix them up.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class TwoUsersIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  private final UUID alice = UUID.randomUUID();
  private final UUID bob = UUID.randomUUID();
  private Notification aliceShared;
  private Notification bobShared;

  /** Alice: the shared one and one more. Bob: the shared one and two more. */
  private void seedBoth() {
    String shared = "shared-" + UUID.randomUUID();
    aliceShared = seed(repository, alice, shared, T0);
    bobShared = seed(repository, bob, shared, T0);
    seed(repository, alice, "alice-only", T0);
    seed(repository, bob, "bob-only-1", T0);
    seed(repository, bob, "bob-only-2", T0);
  }

  @Test
  void should_list_only_the_own_notifications_when_two_users_share_a_source_message() {
    seedBoth();

    get(client, alice, API)
        .expectBody()
        .jsonPath("$.totalElements")
        .isEqualTo(2)
        .jsonPath("$.content[?(@.id=='" + bobShared.id() + "')]")
        .isEmpty();
    get(client, bob, API)
        .expectBody()
        .jsonPath("$.totalElements")
        .isEqualTo(3)
        .jsonPath("$.content[?(@.id=='" + aliceShared.id() + "')]")
        .isEmpty();
  }

  @Test
  void should_count_only_the_own_unread_when_two_users_have_data() {
    seedBoth();

    get(client, alice, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(2);
    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(3);
  }

  @Test
  void should_mark_only_the_own_notifications_when_one_user_marks_everything_read() {
    seedBoth();

    post(client, alice, API + "/read-all").expectBody().jsonPath("$.updated").isEqualTo(2);

    get(client, alice, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(0);
    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(3);
  }

  @Test
  void should_not_read_the_other_users_notification_when_one_marks_it_by_id() {
    seedBoth();

    patch(client, alice, readUri(bobShared.id())).expectStatus().isNotFound();

    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(3);
    get(client, bob, API + "?unread=true")
        .expectBody()
        .jsonPath("$.content[?(@.id=='" + bobShared.id() + "')]")
        .isNotEmpty();
  }

  @Test
  void should_mark_its_own_copy_when_the_other_user_has_the_same_source_message() {
    seedBoth();

    patch(client, alice, readUri(aliceShared.id())).expectStatus().isOk();

    get(client, alice, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(1);
    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(3);
  }
}
