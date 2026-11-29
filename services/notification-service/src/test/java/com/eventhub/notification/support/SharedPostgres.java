package com.eventhub.notification.support;

import java.util.List;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The {@code notification} database of the shared test PostgreSQL. The service reads and writes
 * over R2DBC and only migrates over JDBC (Flyway), so both URLs are provided.
 */
public final class SharedPostgres extends com.eventhub.testsupport.SharedPostgres {

  public SharedPostgres() {
    super("notification");
  }

  @Override
  protected List<String> extraProperties(PostgreSQLContainer postgres) {
    return List.of(
        "spring.r2dbc.url=r2dbc:postgresql://%s:%d/%s"
            .formatted(
                postgres.getHost(),
                postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT),
                postgres.getDatabaseName()),
        "spring.r2dbc.username=" + postgres.getUsername(),
        "spring.r2dbc.password=" + postgres.getPassword(),
        "spring.flyway.url=" + postgres.getJdbcUrl(),
        "spring.flyway.user=" + postgres.getUsername(),
        "spring.flyway.password=" + postgres.getPassword());
  }
}
