package com.eventhub.booking.support;

import static com.eventhub.booking.application.AppFixtures.NOW;

import com.eventhub.booking.application.port.out.FakePaymentGateway;
import com.eventhub.booking.infrastructure.adapter.out.messaging.OutboxBroker;
import com.eventhub.testsupport.TestTokens;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Test doubles for what an integration test cannot take from the environment: a token issuer
 * (Keycloak), the passage of time and a payment gateway the test can pause and make fail.
 */
@TestConfiguration
public class TestSupportConfig {

  /** Validates signature and expiry like production, minus the call to the issuer's JWKS. */
  @Bean
  JwtDecoder jwtDecoder() {
    return TestTokens.jwtDecoder();
  }

  @Bean
  @Primary
  MutableClock testClock() {
    return new MutableClock(NOW);
  }

  /**
   * Primary {@code OutboxBroker}: the real one, with switches to make chosen sends fail or wait.
   */
  @Bean
  @Primary
  ControllableOutboxBroker controllableOutboxBroker(
      @Qualifier("streamBridgeOutboxBroker") OutboxBroker real) {
    return new ControllableOutboxBroker(real);
  }

  /** Wins over the simulated gateway of the test profile: the tests drive this one. */
  @Bean
  @Primary
  FakePaymentGateway controllablePaymentGateway() {
    return new FakePaymentGateway();
  }
}
