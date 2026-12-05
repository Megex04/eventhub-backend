package com.eventhub.booking.support;

import java.util.List;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The booking database of the shared test PostgreSQL (see {@link
 * com.eventhub.testsupport.SharedPostgres}).
 */
public final class SharedPostgres extends com.eventhub.testsupport.SharedPostgres {

  public SharedPostgres() {
    super("booking");
  }

  @Override
  protected List<String> extraProperties(PostgreSQLContainer postgres) {
    return List.of(
        // The stress tests run hundreds of threads against one pool: let them queue for a
        // connection instead of failing.
        "spring.datasource.hikari.maximum-pool-size=40",
        // A context that is cached but idle must not sit on 40 connections (Hikari keeps
        // minimum-idle equal to the maximum by default): it shrinks to one after 10 s.
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.idle-timeout=10000",
        "spring.datasource.hikari.connection-timeout=60000");
  }
}
