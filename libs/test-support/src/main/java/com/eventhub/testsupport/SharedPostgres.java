package com.eventhub.testsupport;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL container per test JVM and database name, started the first time it is asked for
 * and removed by Testcontainers' Ryuk when the JVM exits. Registered as a context initializer
 * (rather than a {@code @DynamicPropertySource}) so every test class gets an identical context
 * configuration and Spring reuses a single cached context instead of booting one per class.
 *
 * <p>Each service extends it with its database name and the properties its data access needs
 * ({@link #extraProperties}): JDBC pool tuning, R2DBC and Flyway URLs...
 */
public abstract class SharedPostgres
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  private static final Map<String, PostgreSQLContainer> CONTAINERS = new ConcurrentHashMap<>();

  private final String database;

  protected SharedPostgres(String database) {
    this.database = database;
  }

  public static PostgreSQLContainer container(String database) {
    return CONTAINERS.computeIfAbsent(
        database,
        name -> {
          PostgreSQLContainer container =
              new PostgreSQLContainer("postgres:17")
                  .withDatabaseName(name)
                  // Every cached Spring context keeps its own pool: leave room for all of them.
                  .withCommand("postgres", "-c", "max_connections=300");
          container.start();
          return container;
        });
  }

  /** Properties on top of the common ones; the container is already running. */
  protected List<String> extraProperties(PostgreSQLContainer postgres) {
    return List.of();
  }

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    PostgreSQLContainer postgres = container(database);
    TestPropertyValues.of(
            "spring.datasource.url=" + postgres.getJdbcUrl(),
            "spring.datasource.username=" + postgres.getUsername(),
            "spring.datasource.password=" + postgres.getPassword(),
            // Required by the resource server config; tests replace the decoder, so it is never
            // called.
            "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://keycloak.test/realms/eventhub")
        .and(extraProperties(postgres).toArray(String[]::new))
        .applyTo(context);
  }
}
