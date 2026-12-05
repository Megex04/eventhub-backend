package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patchWithBody;
import static com.eventhub.notification.support.Http.postWithBody;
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
 * The user is the {@code sub} of the token and nothing else: a {@code userId} in the query or in a
 * body is not read, so asking as somebody else gets no more than the token's own user can see.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class UserFromTokenIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  private final UUID alice = UUID.randomUUID();
  private final UUID bob = UUID.randomUUID();

  @Test
  void should_ignore_a_user_id_in_the_query_when_listing_and_counting() {
    seed(repository, alice, "a-1", T0);
    seed(repository, bob, "b-1", T0);
    seed(repository, bob, "b-2", T0);

    get(client, alice, API + "?userId=" + bob)
        .expectBody()
        .jsonPath("$.totalElements")
        .isEqualTo(1);
    get(client, alice, API + "/unread-count?userId=" + bob)
        .expectBody()
        .jsonPath("$.count")
        .isEqualTo(1);
  }

  @Test
  void should_ignore_a_user_id_in_the_body_when_marking_a_notification_read() {
    Notification bobs = seed(repository, bob, "b-1", T0);

    patchWithBody(
            client, alice, readUri(bobs.id()) + "?userId=" + bob, "{\"userId\":\"" + bob + "\"}")
        .expectStatus()
        .isNotFound();

    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(1);
  }

  @Test
  void should_ignore_a_user_id_in_the_query_and_the_body_when_marking_everything_read() {
    seed(repository, alice, "a-1", T0);
    seed(repository, bob, "b-1", T0);
    seed(repository, bob, "b-2", T0);

    postWithBody(client, alice, API + "/read-all?userId=" + bob, "{\"userId\":\"" + bob + "\"}")
        .expectBody()
        .jsonPath("$.updated")
        .isEqualTo(1);

    get(client, bob, API + "/unread-count").expectBody().jsonPath("$.count").isEqualTo(2);
  }
}
