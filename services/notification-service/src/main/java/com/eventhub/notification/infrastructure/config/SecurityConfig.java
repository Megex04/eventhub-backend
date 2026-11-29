package com.eventhub.notification.infrastructure.config;

import com.eventhub.notification.infrastructure.adapter.in.web.ProblemSecurityHandlers;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Stateless OAuth2 Resource Server. Any authenticated user may use the API (no special role); only
 * the liveness and readiness probes and the info endpoint are public, and everything else, {@code
 * /actuator/prometheus} included, needs a valid JWT. The user is the {@code sub} claim and must be
 * a UUID: a token whose subject is anything else is rejected as invalid, so no use case ever sees a
 * user it cannot own anything for.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

  @Bean
  SecurityWebFilterChain apiSecurityFilterChain(
      ServerHttpSecurity http, ProblemSecurityHandlers problems) {
    return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
        .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
        .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
        .logout(ServerHttpSecurity.LogoutSpec::disable)
        .authorizeExchange(exchanges ->
            exchanges
                .pathMatchers(HttpMethod.GET, "/actuator/health/**", "/actuator/info")
                .permitAll()
                .anyExchange()
                .authenticated())
        .exceptionHandling(
            handling -> handling.authenticationEntryPoint(problems).accessDeniedHandler(problems))
        .oauth2ResourceServer(resourceServer ->
            resourceServer
                .authenticationEntryPoint(problems)
                .accessDeniedHandler(problems)
                .jwt(jwt -> jwt.jwtAuthenticationConverter(subjectMustBeAUuid())))
        .build();
  }

  /**
   * The principal is the token itself; the user id is read from it by the web adapter. The token is
   * built with an (empty) list of authorities because that is what marks it as authenticated.
   */
  private static Converter<Jwt, Mono<AbstractAuthenticationToken>> subjectMustBeAUuid() {
    return jwt ->
        isUuid(jwt.getSubject())
            ? Mono.just(new JwtAuthenticationToken(jwt, List.of()))
            : Mono.error(
                new InvalidBearerTokenException("The subject of the token is not a user id"));
  }

  private static boolean isUuid(String subject) {
    if (subject == null) {
      return false;
    }
    try {
      UUID.fromString(subject);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
