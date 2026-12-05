package com.eventhub.notification.support;

import com.eventhub.notification.application.port.out.NotificationRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Puts the {@link GatedRepository} in front of the real repository, for the tests that import it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class GatedRepositoryConfig {

  @Bean
  @Primary
  GatedRepository gatedRepository(
      @Qualifier("notificationRepository") NotificationRepository real) {
    return new GatedRepository(real);
  }
}
