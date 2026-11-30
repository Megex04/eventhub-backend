package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.conforms;
import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patch;
import static com.eventhub.notification.support.Http.readUri;
import static com.eventhub.notification.support.NotificationFixtures.confirmedWithMarkers;
import static com.eventhub.notification.support.NotificationFixtures.seed;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.WebTest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * A notification carries what a booking was about: ids, amounts. None of it may come back in an
 * error, whoever the notification belongs to. The values are ones nobody else would write.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class ErrorResponsesIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  @Test
  void should_not_repeat_the_payload_of_any_notification_when_a_request_fails() {
    UUID alice = UUID.randomUUID();
    UUID bob = UUID.randomUUID();
    UUID aliceBooking = UUID.randomUUID();
    UUID bobBooking = UUID.randomUUID();
    seed(repository, alice, "a-1", confirmedWithMarkers(aliceBooking, T0), T0);
    Notification bobs = seed(repository, bob, "b-1", confirmedWithMarkers(bobBooking, T0), T0);

    List<String> errors =
        List.of(
            conforms(client.get().uri(API).exchange(), 401),
            conforms(get(client, alice, API + "?size=0"), 400),
            conforms(get(client, alice, API + "?size=banana"), 400),
            conforms(patch(client, alice, API + "/not-a-uuid/read"), 400),
            conforms(patch(client, alice, readUri(bobs.id())), 404),
            conforms(patch(client, alice, readUri(UUID.randomUUID())), 404));

    assertThat(errors)
        .allSatisfy(body ->
            assertThat(body)
                .doesNotContain(aliceBooking.toString())
                .doesNotContain(bobBooking.toString())
                .doesNotContain("4321.09")
                .doesNotContain("PEN")
                .doesNotContain("BOOKING_CONFIRMED")
                .doesNotContain("payload"));
  }
}
