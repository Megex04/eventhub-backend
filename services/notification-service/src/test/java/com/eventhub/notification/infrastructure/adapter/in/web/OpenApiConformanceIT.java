package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.conforms;
import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patch;
import static com.eventhub.notification.support.Http.post;
import static com.eventhub.notification.support.Http.readUri;
import static com.eventhub.notification.support.NotificationFixtures.confirmedWithMarkers;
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
 * Every response of the REST operations is checked against {@code notification-api.yaml}: the
 * status must be declared for that operation, and content type, headers and body (problem+json
 * included, the free {@code payload} excepted) must match, with no property the schema does not
 * declare. A status the code returns but the contract does not declare fails here.
 *
 * <p>The 429 of the stream, and its {@code Retry-After}, is checked when that endpoint exists.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class OpenApiConformanceIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  private final UUID user = UUID.randomUUID();

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  // ---- listNotifications: 200 400 401 ----

  @Test
  void should_conform_when_listing_notifications() {
    seed(repository, user, "m-1", confirmedWithMarkers(UUID.randomUUID(), T0), T0);
    seed(repository, user, "m-2", T0);

    conforms(get(client, user, API), 200);
    conforms(get(client, user, API + "?unread=true&page=0&size=1"), 200);
    conforms(get(client, user, API + "?size=0"), 400);
    conforms(client.get().uri(API).exchange(), 401);
  }

  // ---- getUnreadCount: 200 401 ----

  @Test
  void should_conform_when_counting_the_unread() {
    conforms(get(client, user, API + "/unread-count"), 200);
    conforms(client.get().uri(API + "/unread-count").exchange(), 401);
  }

  // ---- markAllNotificationsRead: 200 401 ----

  @Test
  void should_conform_when_marking_everything_read() {
    seed(repository, user, "m-1", T0);

    conforms(post(client, user, API + "/read-all"), 200);
    conforms(post(client, user, API + "/read-all"), 200);
    conforms(client.post().uri(API + "/read-all").exchange(), 401);
  }

  // ---- markNotificationRead: 200 400 401 404 ----

  @Test
  void should_conform_when_marking_one_notification_read() {
    Notification notification = seed(repository, user, "m-1", T0);
    Notification foreign = seed(repository, UUID.randomUUID(), "f-1", T0);

    conforms(patch(client, user, readUri(notification.id())), 200);
    conforms(patch(client, user, readUri(notification.id())), 200);
    conforms(patch(client, user, API + "/not-a-uuid/read"), 400);
    conforms(client.patch().uri(readUri(notification.id())).exchange(), 401);
    conforms(patch(client, user, readUri(UUID.randomUUID())), 404);
    conforms(patch(client, user, readUri(foreign.id())), 404);
  }
}
