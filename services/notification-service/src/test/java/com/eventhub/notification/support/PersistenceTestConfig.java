package com.eventhub.notification.support;

import com.eventhub.notification.infrastructure.adapter.out.persistence.R2dbcNotificationRepository;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.r2dbc.core.DatabaseClient;
import tools.jackson.databind.json.JsonMapper;

@TestConfiguration(proxyBeanMethods = false)
public class PersistenceTestConfig {

  @Bean
  JsonMapper jsonMapper() {
    return JsonMapper.builder().build();
  }

  @Bean
  R2dbcNotificationRepository notificationRepository(DatabaseClient client, JsonMapper json) {
    return new R2dbcNotificationRepository(client, json);
  }
}
