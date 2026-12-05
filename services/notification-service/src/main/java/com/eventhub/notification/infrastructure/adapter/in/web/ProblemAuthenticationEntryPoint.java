package com.eventhub.notification.infrastructure.adapter.in.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * A 401 raised inside the security chain never reaches a controller, so it is rendered here, as the
 * same problem+json every other failure uses. The reason a token was rejected (expired, bad
 * signature, subject that is not a UUID) is not told to the client: only that it is not valid.
 *
 * <p>There is no 403 handler on purpose: every authenticated user may use the whole API (no roles,
 * no method security), so the chain has no rule that can deny a user it has already authenticated.
 */
@Component
public class ProblemAuthenticationEntryPoint implements ServerAuthenticationEntryPoint {

  private final ProblemWriter writer;

  ProblemAuthenticationEntryPoint(ProblemWriter writer) {
    this.writer = writer;
  }

  @Override
  public Mono<Void> commence(ServerWebExchange exchange, AuthenticationException error) {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.WWW_AUTHENTICATE, challenge(exchange, error));
    return writer.write(
        exchange,
        ProblemWriter.problem(
            HttpStatus.UNAUTHORIZED,
            "unauthorized",
            "Unauthorized",
            "A valid bearer token is required",
            exchange),
        headers);
  }

  /**
   * RFC 6750: a token that was sent and rejected is {@code invalid_token}; none sent is a bare
   * challenge.
   */
  private static String challenge(ServerWebExchange exchange, AuthenticationException error) {
    boolean tokenWasSent =
        exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION);
    return tokenWasSent && error instanceof OAuth2AuthenticationException
        ? "Bearer error=\"invalid_token\""
        : "Bearer";
  }
}
