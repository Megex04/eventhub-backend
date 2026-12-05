package com.eventhub.notification.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;

/**
 * A slice with the database only: R2DBC, Flyway (the real migrations) and the repository, against
 * the shared PostgreSQL container, with BlockHound watching. No web, no broker, no security.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@DataR2dbcTest
@ContextConfiguration(initializers = SharedPostgres.class)
@Import(PersistenceTestConfig.class)
@ExtendWith(BlockHoundExtension.class)
public @interface PersistenceTest {}
