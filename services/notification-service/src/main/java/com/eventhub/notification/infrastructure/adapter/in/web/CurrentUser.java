package com.eventhub.notification.infrastructure.adapter.in.web;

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

  Mono<UUID> id() {
    return ReactiveSecurityContextHolder.getContext()
        .map(SecurityContext::getAuthentication)
        .cast(JwtAuthenticationToken.class)
        .map(token -> UUID.fromString(token.getToken().getSubject()))
        // Never answer on behalf of nobody: the chain turns this into its own 401.
        .switchIfEmpty(
            Mono.error(
                () -> new AuthenticationCredentialsNotFoundException("No authenticated user")));
  }
}
