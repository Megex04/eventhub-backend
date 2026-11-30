package com.eventhub.notification.infrastructure.adapter.in.web;

import static com.eventhub.notification.support.Conformance.conforms;
import static com.eventhub.notification.support.Http.API;
import static com.eventhub.notification.support.Http.get;
import static com.eventhub.notification.support.Http.patch;
import static com.eventhub.notification.support.NotificationFixtures.seed;
import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.support.WebTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Paging limits and malformed parameters. Every rejection is the same {@code validation-failed}
 * problem with {@code errors[field, message]}, and none of them repeats what was rejected.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@WebTest
class RequestValidationIT {

  private final UUID user = UUID.randomUUID();

  @Autowired private WebTestClient client;
  @Autowired private NotificationRepository repository;

  // ---- the limits of the contract ----

  @Test
  void should_accept_the_largest_size_the_contract_allows_when_it_is_exactly_the_limit() {
    seed(repository, user, "m-1", Instant.parse("2026-12-01T10:00:00Z"));

    conforms(get(client, user, API + "?size=100"), 200);
  }

  @Test
  void should_accept_the_smallest_size_and_the_first_page_when_they_are_exactly_the_limit() {
    conforms(get(client, user, API + "?size=1&page=0"), 200);
  }

  @ParameterizedTest
  @CsvSource({
    "size,0",
    "size,101",
    "size,-5",
    "size,2147483648",
    "page,-1",
    "size,banana",
    "page,banana",
    "unread,maybe"
  })
  void should_answer_400_naming_the_parameter_and_not_its_value_when_a_query_parameter_is_invalid(
      String parameter, String value) {
    String body = conforms(get(client, user, API + "?" + parameter + "=" + value), 400);

    assertThat(body)
        .contains("\"type\":\"https://eventhub.dev/problems/validation-failed\"")
        .contains("\"errors\":[{")
        .contains("\"field\":\"" + parameter + "\"");
    // Only the errors: a short value such as 0 is also in the status and in the type.
    assertThat(errorsOf(body)).doesNotContain(value);
  }

  @Test
  void should_write_the_message_in_english_when_the_jvm_has_another_locale() {
    java.util.Locale before = java.util.Locale.getDefault();
    try {
      java.util.Locale.setDefault(java.util.Locale.forLanguageTag("es-PE"));

      String body = conforms(get(client, user, API + "?size=0"), 400);

      assertThat(body).contains("must be greater than or equal to 1");
    } finally {
      java.util.Locale.setDefault(before);
    }
  }

  @Test
  void should_name_the_parameter_in_each_error_when_two_parameters_are_invalid_at_once() {
    String body = conforms(get(client, user, API + "?size=0&page=-1"), 400);

    assertThat(body).contains("\"field\":\"size\"").contains("\"field\":\"page\"");
  }

  @Test
  void should_answer_400_naming_the_id_and_not_its_value_when_the_id_is_not_a_uuid() {
    String body = conforms(patch(client, user, API + "/banana-id/read"), 400);

    assertThat(body)
        .contains("\"type\":\"https://eventhub.dev/problems/validation-failed\"")
        .contains("\"field\":\"notificationId\"");
    assertThat(withoutTraceId(body).replace("/api/v1/notifications/banana-id/read", ""))
        .doesNotContain("banana-id");
  }

  // ---- helpers ----

  /**
   * The {@code errors} member of the problem, which is where a rejected value could be repeated.
   */
  private static String errorsOf(String body) {
    return withoutTraceId(body.substring(body.indexOf("\"errors\"")));
  }

  /** The trace id is hexadecimal and random: it could contain what a test looks for. */
  private static String withoutTraceId(String body) {
    return body.replaceAll(",?\"traceId\":\"[0-9a-f]{32}\"", "");
  }
}
