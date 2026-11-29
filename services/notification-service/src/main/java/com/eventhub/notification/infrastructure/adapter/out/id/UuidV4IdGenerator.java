package com.eventhub.notification.infrastructure.adapter.out.id;

import com.eventhub.notification.application.port.out.IdGenerator;
import java.util.UUID;

/** Random (v4) ids, generated here and never by the database. */
public final class UuidV4IdGenerator implements IdGenerator {

  @Override
  public UUID newId() {
    return UUID.randomUUID();
  }
}
