package com.eventhub.notification.infrastructure.adapter.in.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 401 and 403 raised inside the security chain never reach a controller, so they are rendered here,
 * as the same problem+json every other failure uses. The reason a token was rejected (expired, bad
 * signature, subject that is not a UUID) is not told to the client: only that it is not valid.
 */
@Component
public class ProblemSecurityHandlers
    implements ServerAuthenticationEntryPoint, ServerAccessDeniedHandler {

  private final ProblemWriter writer;

  ProblemSecurityHandlers(ProblemWriter writer) {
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

  @Override
  public Mono<Void> handle(ServerWebExchange exchange, AccessDeniedException error) {
    return writer.write(
        exchange,
        ProblemWriter.problem(
            HttpStatus.FORBIDDEN,
            "forbidden",
            "Forbidden",
            "You are not allowed to do this",
            exchange),
        new HttpHeaders());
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
