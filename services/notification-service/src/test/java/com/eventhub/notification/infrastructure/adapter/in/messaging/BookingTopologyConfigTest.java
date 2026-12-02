package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.eventhub.notification.support.BookingEvents;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The names of the topology in {@code application.yml} are the ones booking publishes under: the
 * routing keys come from the contract (each schema states its own), the exchange and the queue are
 * the ones of CLAUDE.md and ADR 0008, and the consumer is configured as the annex demands.
 */
class BookingTopologyConfigTest {

  private static final String IN = "spring.cloud.stream.bindings.bookingEvents-in-0.";
  private static final String RABBIT =
      "spring.cloud.stream.rabbit.bindings.bookingEvents-in-0.consumer.";
  private static final Path CONTRACTS =
      Path.of("../../contracts/events").toAbsolutePath().normalize();
  private static final Pattern ROUTING_KEY = Pattern.compile("Routing key: `([^`]+)`");

  private final Properties yml = load();

  @Test
  void should_bind_the_queue_to_the_four_routing_keys_the_contract_gives_when_it_is_declared() {
    Set<String> bound = Set.of(yml.getProperty(RABBIT + "binding-routing-key").split(","));

    assertThat(bound)
        .containsExactlyInAnyOrder(
            contractKey("booking-confirmed"),
            contractKey("booking-expired"),
            contractKey("booking-cancelled"),
            contractKey("booking-payment-refunded"));
    assertThat(yml.getProperty(RABBIT + "binding-routing-key-delimiter")).isEqualTo(",");
  }

  @Test
  void should_not_bind_the_booking_created_key_when_it_never_notifies() {
    assertThat(yml.getProperty(RABBIT + "binding-routing-key"))
        .doesNotContain(contractKey("booking-created"));
  }

  @Test
  void should_use_the_routing_keys_of_the_contract_when_the_fixtures_publish() {
    assertThat(
            Stream.of(
                    BookingEvents.confirmed(),
                    BookingEvents.expired(),
                    BookingEvents.cancelled(),
                    BookingEvents.paymentRefunded(),
                    BookingEvents.created())
                .map(BookingEvents.Event::routingKey))
        .containsExactly(
            contractKey("booking-confirmed"),
            contractKey("booking-expired"),
            contractKey("booking-cancelled"),
            contractKey("booking-payment-refunded"),
            contractKey("booking-created"));
  }

  @Test
  void should_consume_from_the_shared_exchange_with_a_dead_letter_queue_when_it_is_configured() {
    assertThat(yml.getProperty(IN + "destination")).isEqualTo("eventhub.events");
    assertThat(yml.getProperty(RABBIT + "exchange-type")).isEqualTo("topic");
    assertThat(yml.getProperty(IN + "group")).isEqualTo("notification-booking-events");
    assertThat(yml.getProperty(RABBIT + "queue-name-group-only")).isEqualTo("true");
    assertThat(yml.getProperty(RABBIT + "dead-letter-queue-name"))
        .isEqualTo("notification-booking-events.dlq");
    assertThat(yml.getProperty(RABBIT + "auto-bind-dlq")).isEqualTo("true");
    assertThat(yml.getProperty(RABBIT + "republish-to-dlq")).isEqualTo("true");
    assertThat(yml.getProperty(RABBIT + "requeue-rejected")).isEqualTo("false");
  }

  @Test
  void should_read_one_message_at_a_time_when_the_consumer_is_configured() {
    assertThat(yml.getProperty(IN + "consumer.concurrency")).isEqualTo("1");
    assertThat(yml.getProperty(RABBIT + "prefetch")).isEqualTo("1");
  }

  @Test
  void should_wait_for_the_use_case_less_than_the_longest_backoff_when_the_defaults_apply() {
    Duration blockTimeout =
        DurationStyle.detectAndParse(
            yml.getProperty("eventhub.notification.messaging.block-timeout"));
    Duration longestBackoff =
        Duration.ofMillis(Long.parseLong(yml.getProperty(IN + "consumer.back-off-max-interval")));

    assertThat(blockTimeout).isLessThan(longestBackoff);
  }

  // ---- helpers ----

  private static Properties load() {
    YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yml"));
    return yaml.getObject();
  }

  /** The routing key a schema of the contract states in its description. */
  private static String contractKey(String schema) {
    try {
      String json = Files.readString(CONTRACTS.resolve(schema + ".v1.schema.json"));
      String description =
          JsonMapper.builder().build().readTree(json).get("description").asString();
      Matcher found = ROUTING_KEY.matcher(description);
      assertThat(found.find()).as("routing key in the description of " + schema).isTrue();
      return found.group(1);
    } catch (IOException e) {
      throw new AssertionError("could not read the schema " + schema, e);
    }
  }
}
