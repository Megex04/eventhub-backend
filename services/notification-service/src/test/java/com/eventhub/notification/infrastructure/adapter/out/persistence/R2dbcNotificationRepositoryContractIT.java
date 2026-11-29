package com.eventhub.notification.infrastructure.adapter.out.persistence;

import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.port.out.NotificationRepositoryContract;
import com.eventhub.notification.support.PersistenceTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;

/**
 * The very suite the in-memory fake passes, run against PostgreSQL over R2DBC: so the fake the
 * use-case tests rely on cannot drift from the real adapter.
 */
@PersistenceTest
class R2dbcNotificationRepositoryContractIT extends NotificationRepositoryContract {

  @Autowired private R2dbcNotificationRepository adapter;
  @Autowired private DatabaseClient client;

  @Override
  protected NotificationRepository createRepository() {
    client.sql("TRUNCATE notification RESTART IDENTITY").then().block();
    return adapter;
  }
}
