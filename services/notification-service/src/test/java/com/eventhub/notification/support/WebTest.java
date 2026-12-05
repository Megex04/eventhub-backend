package com.eventhub.notification.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/**
 * The whole service on a real Netty port, against the shared PostgreSQL, with the tokens checked by
 * a test key instead of an issuer, a probe controller to provoke every kind of failure, and
 * BlockHound watching. Used together with {@code @SpringBootTest(webEnvironment = RANDOM_PORT)},
 * which each class declares so it can set its own properties.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ActiveProfiles("test")
@AutoConfigureWebTestClient
@AutoConfigureMetrics
@ContextConfiguration(initializers = SharedPostgres.class)
@Import({WebTestSupportConfig.class, ProbeController.class})
@ExtendWith(BlockHoundExtension.class)
public @interface WebTest {}
