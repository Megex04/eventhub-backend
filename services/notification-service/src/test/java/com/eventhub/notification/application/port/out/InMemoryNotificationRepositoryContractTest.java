package com.eventhub.notification.application.port.out;

/** Runs the repository contract against the fake the use-case tests are built on. */
class InMemoryNotificationRepositoryContractTest extends NotificationRepositoryContract {

  @Override
  protected NotificationRepository createRepository() {
    return new InMemoryNotificationRepository();
  }
}
