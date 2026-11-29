package com.eventhub.notification.support;

import com.eventhub.testsupport.TestTokens;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

/** What an integration test cannot take from the environment: a token issuer (Keycloak). */
@TestConfiguration(proxyBeanMethods = false)
public class WebTestSupportConfig {

  /** Validates signature and expiry like production, minus the call to the issuer's JWKS. */
  @Bean
  @Primary
  ReactiveJwtDecoder testJwtDecoder() {
    return TestTokens.reactiveJwtDecoder();
  }
}
