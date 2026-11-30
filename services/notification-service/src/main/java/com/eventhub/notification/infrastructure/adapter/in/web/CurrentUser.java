package com.eventhub.notification.infrastructure.adapter.in.web;

import java.time.Instant;
import java.util.UUID;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * The user a request acts for: the {@code sub} of its token, and nothing else. A {@code userId} in
 * the query, in a header or in a body is never read. The security chain has already refused every
 * token whose subject is not a UUID, so the parse here cannot fail on a request that got this far.
 */
@Component
class CurrentUser {

  /**
   * The user and the instant the token they came with expires; null when it carries no {@code exp}.
   */
  record Session(UUID userId, Instant expiresAt) {}

  Mono<UUID> id() {
    return session().map(Session::userId);
  }

  Mono<Session> session() {
    return ReactiveSecurityContextHolder.getContext()
        .map(SecurityContext::getAuthentication)
        .cast(JwtAuthenticationToken.class)
        .map(token ->
            new Session(
                UUID.fromString(token.getToken().getSubject()), token.getToken().getExpiresAt()))
        // Never answer on behalf of nobody: the chain turns this into its own 401.
        .switchIfEmpty(
            Mono.error(
                () -> new AuthenticationCredentialsNotFoundException("No authenticated user")));
  }
}
