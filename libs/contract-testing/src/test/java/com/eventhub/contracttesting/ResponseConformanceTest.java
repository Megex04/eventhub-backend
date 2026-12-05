package com.eventhub.contracttesting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The conformance check has to fail on a wrong response, or a test built on it proves nothing. Each
 * test here hands it a response that is deliberately incorrect, or deliberately fine.
 */
class ResponseConformanceTest {

  private static final Map<String, List<String>> JSON =
      Map.of("Content-Type", List.of("application/json"));
  private static final Map<String, List<String>> PROBLEM =
      Map.of("Content-Type", List.of("application/problem+json"));

  private static final String UNREAD_PATH = "/api/v1/notifications/unread-count";
  private static final String STREAM_PATH = "/api/v1/notifications/stream";
  private static final String TOO_MANY_STREAMS =
      "{\"type\":\"https://eventhub.dev/problems/too-many-streams\","
          + "\"title\":\"Too many streams\",\"status\":429}";

  private final ResponseConformance strict =
      ResponseConformance.forContract("notification-api.yaml").rejectingUndeclaredProperties();
  private final ResponseConformance lenient =
      ResponseConformance.forContract("notification-api.yaml");

  // ---- the response is what the contract says ----

  @Test
  void should_accept_a_response_that_the_contract_declares() {
    assertThatCode(() -> strict.assertConforms("GET", UNREAD_PATH, 200, JSON, "{\"count\":3}"))
        .doesNotThrowAnyException();
  }

  @Test
  void should_fail_when_the_status_is_not_declared_for_the_operation() {
    assertThatThrownBy(() -> strict.assertConforms("GET", UNREAD_PATH, 418, JSON, "{}"))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  void should_fail_when_a_required_field_is_missing() {
    assertThatThrownBy(() -> strict.assertConforms("GET", UNREAD_PATH, 200, JSON, "{}"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("count");
  }

  // ---- headers: the Retry-After of the 429 ----

  @Test
  void should_fail_when_the_retry_after_of_the_429_is_missing() {
    assertThatThrownBy(
            () -> strict.assertConforms("GET", STREAM_PATH, 429, PROBLEM, TOO_MANY_STREAMS))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Retry-After");
  }

  @Test
  void should_accept_the_429_when_the_retry_after_is_there() {
    assertThatCode(() ->
            strict.assertConforms(
                "GET",
                STREAM_PATH,
                429,
                Map.of(
                    "Content-Type", List.of("application/problem+json"),
                    "Retry-After", List.of("5")),
                TOO_MANY_STREAMS))
        .doesNotThrowAnyException();
  }

  @Test
  void should_fail_when_the_retry_after_is_not_a_positive_number_of_seconds() {
    assertThatThrownBy(() ->
            strict.assertConforms(
                "GET",
                STREAM_PATH,
                429,
                Map.of(
                    "Content-Type", List.of("application/problem+json"),
                    "Retry-After", List.of("0")),
                TOO_MANY_STREAMS))
        .isInstanceOf(AssertionError.class);
  }

  // ---- properties the schema does not declare (opt-in) ----

  @Test
  void should_fail_when_a_response_has_a_field_the_schema_does_not_declare() {
    assertThatThrownBy(
            () -> strict.assertConforms("GET", UNREAD_PATH, 200, JSON, "{\"count\":3,\"extra\":1}"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.extra");
  }

  @Test
  void should_not_look_for_undeclared_fields_when_the_check_was_not_asked_for() {
    assertThatCode(() ->
            lenient.assertConforms("GET", UNREAD_PATH, 200, JSON, "{\"count\":3,\"extra\":1}"))
        .doesNotThrowAnyException();
  }

  @Test
  void should_name_the_path_of_a_nested_field_when_it_is_not_declared() {
    String page =
        "{\"content\":[{\"id\":\"11111111-1111-4111-8111-111111111111\",\"cursor\":1,"
            + "\"type\":\"BOOKING_EXPIRED\",\"payload\":{},\"createdAt\":\"2026-12-01T10:00:00Z\","
            + "\"surprise\":true}],\"page\":0,\"size\":20,\"totalElements\":1,\"totalPages\":1}";

    assertThatThrownBy(() -> strict.assertConforms("GET", "/api/v1/notifications", 200, JSON, page))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.content[0].surprise");
  }

  @Test
  void should_accept_a_payload_with_any_content_when_the_schema_leaves_it_free() {
    String body =
        "{\"id\":\"11111111-1111-4111-8111-111111111111\",\"cursor\":7,"
            + "\"type\":\"BOOKING_EXPIRED\",\"createdAt\":\"2026-12-01T10:00:00.123456Z\","
            + "\"payload\":{\"anything\":{\"deep\":[1,\"two\",{\"three\":null}]},\"x\":true}}";

    assertThatCode(() ->
            strict.assertConforms(
                "PATCH",
                "/api/v1/notifications/11111111-1111-4111-8111-111111111111/read",
                200,
                JSON,
                body))
        .doesNotThrowAnyException();
  }

  @Test
  void should_find_the_undeclared_field_of_an_error_when_the_problem_has_one() {
    String problem =
        "{\"type\":\"https://eventhub.dev/problems/unauthorized\",\"title\":\"Unauthorized\","
            + "\"status\":401,\"stack\":\"at com.eventhub...\"}";

    assertThatThrownBy(() -> strict.assertConforms("GET", UNREAD_PATH, 401, PROBLEM, problem))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.stack");
  }

  // ---- the defaults of the contract ----

  @Test
  void should_read_the_default_of_a_parameter_when_the_contract_declares_one() {
    assertThat(lenient.parameterDefault("GET", "/api/v1/notifications", "size")).isEqualTo("20");
    assertThat(lenient.parameterDefault("GET", "/api/v1/notifications", "page")).isEqualTo("0");
    assertThat(lenient.parameterDefault("GET", "/api/v1/notifications", "unread"))
        .isEqualTo("false");
  }

  @Test
  void should_answer_null_when_the_parameter_has_no_default() {
    assertThat(lenient.parameterDefault("GET", "/api/v1/notifications/stream", "Last-Event-ID"))
        .isNull();
  }

  // ---- a JSON that is not a response: the data of a server-sent event ----

  private static final String NOTIFICATION =
      "{\"id\":\"11111111-1111-4111-8111-111111111111\",\"cursor\":7,"
          + "\"type\":\"BOOKING_EXPIRED\",\"createdAt\":\"2026-12-01T10:00:00.123456Z\","
          + "\"payload\":{\"anything\":[1,{\"x\":null}]}}";

  @Test
  void should_accept_a_json_that_matches_the_named_schema() {
    assertThatCode(() -> strict.assertSchemaConforms("Notification", NOTIFICATION))
        .doesNotThrowAnyException();
  }

  @Test
  void should_fail_when_the_json_lacks_a_field_the_named_schema_requires() {
    String withoutCursor = NOTIFICATION.replace("\"cursor\":7,", "");

    assertThatThrownBy(() -> strict.assertSchemaConforms("Notification", withoutCursor))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("cursor");
  }

  @Test
  void should_fail_when_the_json_has_a_field_the_named_schema_does_not_declare() {
    String withExtra = NOTIFICATION.replace("\"cursor\":7,", "\"cursor\":7,\"stack\":\"x\",");

    assertThatThrownBy(() -> strict.assertSchemaConforms("Notification", withExtra))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.stack");
  }

  @Test
  void should_fail_when_the_schema_is_not_in_the_contract() {
    assertThatThrownBy(() -> strict.assertSchemaConforms("Nope", "{}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Nope");
  }

  // ---- allOf and $ref ----

  @Test
  void should_see_the_fields_of_every_allof_part_as_declared() {
    ResponseConformance dogs = allOfContract();

    assertThatCode(() ->
            dogs.assertConforms(
                "GET",
                "/dogs/rex",
                200,
                JSON,
                "{\"id\":\"1\",\"name\":\"Rex\",\"owner\":{\"email\":\"a@b.c\"},"
                    + "\"tags\":{\"any\":{\"thing\":1}}}"))
        .doesNotThrowAnyException();
  }

  @Test
  void should_fail_on_a_field_no_allof_part_declares() {
    assertThatThrownBy(() ->
            allOfContract()
                .assertConforms("GET", "/dogs/rex", 200, JSON, "{\"id\":\"1\",\"color\":\"red\"}"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.color");
  }

  @Test
  void should_fail_on_a_nested_field_reached_through_a_ref_inside_allof() {
    assertThatThrownBy(() ->
            allOfContract()
                .assertConforms(
                    "GET",
                    "/dogs/rex",
                    200,
                    JSON,
                    "{\"id\":\"1\",\"owner\":{\"email\":\"a@b.c\",\"phone\":\"1\"}}"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$.owner.phone");
  }

  @Test
  void should_check_every_element_of_an_array_of_allof_objects() {
    assertThatThrownBy(() ->
            allOfContract()
                .assertConforms(
                    "GET", "/dogs", 200, JSON, "[{\"id\":\"1\"},{\"id\":\"2\",\"extra\":1}]"))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("$[1].extra");
  }

  private static ResponseConformance allOfContract() {
    return ResponseConformance.forSpec(Path.of("src/test/resources/openapi/allof-api.yaml"))
        .rejectingUndeclaredProperties();
  }
}
