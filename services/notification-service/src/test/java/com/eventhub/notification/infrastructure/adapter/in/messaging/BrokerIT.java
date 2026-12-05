package com.eventhub.notification.infrastructure.adapter.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.LiveDeliveryFailures;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.service.RecordNotificationService;
import com.eventhub.notification.domain.Notification;
import com.eventhub.notification.support.ScriptedRecordNotification;
import com.eventhub.notification.support.StreamIT;
import com.eventhub.notification.support.WebTest;
import com.eventhub.testsupport.SharedRabbit;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.stream.binding.BindingsLifecycleController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What every test of the consumer on a real RabbitMQ and PostgreSQL shares. All of them declare the
 * same configuration here, so the three classes use one cached Spring context instead of one each
 * (every extra context keeps a pool, a binder and a web server alive for the rest of the run).
 *
 * <p>The binding does not start with the context (see {@code application-test.yml}); each test
 * starts it and stops it, so the test is the only consumer of the queue. The use case is the real
 * one with a script on top ({@link ScriptedRecordNotification}); a message with no script reaches
 * the real one untouched.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "eventhub.notification.messaging.block-timeout=1s")
@WebTest
@Import(BrokerIT.Scripted.class)
@Timeout(180)
abstract class BrokerIT extends StreamIT {

  protected static final String BINDING = "bookingEvents-in-0";
  protected static final String EXCHANGE = "eventhub.events";
  protected static final String QUEUE = "notification-booking-events";
  protected static final String DLQ = "notification-booking-events.dlq";
  protected static final Duration PATIENCE = Duration.ofSeconds(30);

  /** The real use case with a script on top. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Scripted {

    @Bean
    @Primary
    ScriptedRecordNotification scriptedRecordNotification(
        NotificationRepository repository,
        NotificationBroadcaster broadcaster,
        IdGenerator ids,
        Clock clock,
        LiveDeliveryFailures failures) {
      return new ScriptedRecordNotification(
          new RecordNotificationService(repository, broadcaster, ids, clock, failures));
    }
  }

  @DynamicPropertySource
  static void broker(DynamicPropertyRegistry registry) {
    registry.add("spring.rabbitmq.host", SharedRabbit::host);
    registry.add("spring.rabbitmq.port", SharedRabbit::amqpPort);
    registry.add("spring.rabbitmq.username", SharedRabbit::adminUsername);
    registry.add("spring.rabbitmq.password", SharedRabbit::adminPassword);
  }

  @Autowired protected RabbitTemplate rabbit;
  @Autowired protected AmqpAdmin admin;
  @Autowired protected BindingsLifecycleController bindings;
  @Autowired protected DatabaseClient database;
  @Autowired protected MeterRegistry registry;
  @Autowired protected ScriptedRecordNotification scripted;

  private double[] before;

  @BeforeEach
  void startTheConsumer() {
    bindings.start(BINDING);
    admin.purgeQueue(QUEUE);
    admin.purgeQueue(DLQ);
    scripted.reset();
    before = counts();
  }

  @AfterEach
  void stopTheConsumer() {
    bindings.stop(BINDING);
  }

  // ---- what happened to the messages ----

  protected enum Outcome {
    RECORDED,
    DUPLICATE,
    IGNORED,
    POISON,
    FAILED
  }

  /** The five outcomes and the dead letters, in that order. */
  private double[] counts() {
    double[] counts = new double[Outcome.values().length + 1];
    for (Outcome outcome : Outcome.values()) {
      counts[outcome.ordinal()] =
          registry
              .get("notification.messages.consumed")
              .tag("outcome", outcome.name().toLowerCase())
              .counter()
              .count();
    }
    counts[Outcome.values().length] =
        registry.get("notification.messages.dead.lettered").counter().count();
    return counts;
  }

  /** Attempts with this outcome since the test began. */
  protected double delta(Outcome outcome) {
    return counts()[outcome.ordinal()] - before[outcome.ordinal()];
  }

  protected double deltaDead() {
    return counts()[Outcome.values().length] - before[Outcome.values().length];
  }

  /**
   * The retries are over when nothing else moves: no second dead letter and no further attempt.
   * Longer than the longest wait between attempts (800 ms) in the test profile.
   */
  protected void assertNothingMoreHappens() {
    double[] settled = counts();
    await()
        .during(Duration.ofMillis(1500))
        .atMost(PATIENCE)
        .until(() -> Arrays.equals(counts(), settled));
    assertThat(rabbit.receive(DLQ, 1)).as("a second dead letter").isNull();
  }

  // ---- the broker ----

  protected void send(String routingKey, byte[] body) {
    rabbit.send(
        EXCHANGE,
        routingKey,
        MessageBuilder.withBody(body).setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
  }

  protected Message receiveDead() {
    Message dead = rabbit.receive(DLQ, PATIENCE.toMillis());
    assertThat(dead).as("a message in " + DLQ).isNotNull();
    return dead;
  }

  /** Messages ready in the main queue (what was acknowledged is gone from it). */
  protected int queued() {
    Properties properties = admin.getQueueProperties(QUEUE);
    return properties == null
        ? -1
        : ((Number) properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT)).intValue();
  }

  // ---- the database ----

  protected List<Notification> notificationsOf(UUID user) {
    return repository.findAfter(user, 0, 100).collectList().block(Duration.ofSeconds(5));
  }

  protected List<String> storedPayloads(UUID user) {
    return database
        .sql("SELECT payload::text FROM notification WHERE user_id = :user ORDER BY cursor")
        .bind("user", user)
        .map(row -> row.get(0, String.class))
        .all()
        .collectList()
        .block(Duration.ofSeconds(5));
  }
}
