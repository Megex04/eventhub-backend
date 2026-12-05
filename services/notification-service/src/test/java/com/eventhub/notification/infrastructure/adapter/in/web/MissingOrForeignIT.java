package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Http.readUri;
import static com.eventhub.notification.support.NotificationFixtures.seed;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.TestTokens;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Marking somebody else's notification read and marking one that does not exist are answered the
 * same, down to the last byte: a caller cannot learn which ids exist. Only what is bound to the
 * request itself may differ: the {@code traceId}, the {@code instance} (the path asked for) and the
 * {@code Date} header.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class MissingOrForeignIT {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  @Test
  void should_answer_the_same_status_headers_and_body_when_it_is_foreign_or_does_not_exist() {
    UUID alice = UUID.randomUUID();
    Notification bobs = seed(repository, UUID.randomUUID(), "b-1", T0);
    UUID correlationId = UUID.randomUUID();

    Answer foreign = markRead(alice, bobs.id(), correlationId);
    Answer missing = markRead(alice, UUID.randomUUID(), correlationId);

    assertThat(foreign.status()).isEqualTo(404);
    assertThat(missing.status()).isEqualTo(foreign.status());
    assertThat(missing.headers()).isEqualTo(foreign.headers());
    assertThat(missing.body()).isEqualTo(foreign.body());
  }

  @Test
  void should_leave_the_foreign_notification_untouched_when_somebody_else_tries_to_read_it() {
    UUID owner = UUID.randomUUID();
    Notification owned = seed(repository, owner, "o-1", T0);

    markRead(UUID.randomUUID(), owned.id(), UUID.randomUUID());

    assertThat(repository.findById(owned.id()).block().isRead()).isFalse();
  }

  // ---- helpers ----

  private record Answer(int status, Map<String, List<String>> headers, String body) {}

  private Answer markRead(UUID user, UUID notificationId, UUID correlationId) {
    EntityExchangeResult<String> result =
        client
            .patch()
            .uri(readUri(notificationId))
            .header("X-Correlation-Id", correlationId.toString())
            .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
            .exchange()
            .expectBody(String.class)
            .returnResult();
    Map<String, List<String>> headers =
        new LinkedHashMap<>(result.getResponseHeaders().asMultiValueMap());
    headers.keySet().removeIf(name -> name.equalsIgnoreCase("Date"));
    return new Answer(
        result.getStatus().value(), headers, withoutRequestBoundMembers(result.getResponseBody()));
  }

  /** Drops {@code traceId} and {@code instance}, the two members that belong to the request. */
  private static String withoutRequestBoundMembers(String body) {
    return body.replaceAll(",?\"traceId\":\"[0-9a-f]{32}\"", "")
        .replaceAll(",?\"instance\":\"[^\"]*\"", "");
  }
}
