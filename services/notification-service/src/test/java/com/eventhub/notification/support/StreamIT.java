package com.eventhub.notification.support;

import com.eventhub.notification.application.port.out.IdGenerator;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.testsupport.TestTokens;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/**
 * What the stream tests share: the port of the running service, and the real {@code
 * RecordNotification} use case, built by hand, to store and publish as production does. The
 * subclass brings the Spring Boot annotations, so it can set its own properties.
 */
public abstract class StreamIT {

  protected static final String STREAM = "/api/v1/notifications/stream";

  @Value("${local.server.port}")
  protected int port;

  @Autowired protected NotificationRepository repository;
  @Autowired protected NotificationBroadcaster broadcaster;
  @Autowired protected IdGenerator ids;
  @Autowired protected Clock clock;

  protected Recorder recorder;

  @BeforeEach
  void buildRecorder() {
    recorder = new Recorder(repository, broadcaster, ids, clock);
  }

  protected SseClient open(UUID user) {
    return SseClient.open(port, TestTokens.forUser(user));
  }

  protected SseClient resume(UUID user, long lastEventId) {
    return SseClient.resuming(port, TestTokens.forUser(user), lastEventId);
  }
}
