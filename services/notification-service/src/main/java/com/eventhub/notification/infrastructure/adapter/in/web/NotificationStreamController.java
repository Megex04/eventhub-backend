package com.eventhub.notification.infrastructure.adapter.in.web;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase;
import com.eventhub.notification.domain.InvalidValueException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * {@code GET /api/v1/notifications/stream}, written by hand: it is not generated, because the
 * contract describes an event stream, not a body. Every refusal (401, 400, 429) happens before
 * anything is written, so it is still a plain problem answer; once the stream opens, each event is
 * written and flushed as it comes.
 */
@RestController
class NotificationStreamController {

  /** What the contract allows as {@code Last-Event-ID}: a cursor of at most 18 digits. */
  private static final Pattern LAST_EVENT_ID = Pattern.compile("^\\d{1,18}$");

  private final StreamNotificationsUseCase streams;
  private final CurrentUser currentUser;
  private final StreamEventMapper events;
  private final Clock clock;

  NotificationStreamController(
      StreamNotificationsUseCase streams,
      CurrentUser currentUser,
      StreamEventMapper events,
      Clock clock) {
    this.streams = streams;
    this.currentUser = currentUser;
    this.events = events;
    this.clock = clock;
  }

  @GetMapping(path = "/api/v1/notifications/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  Mono<Void> stream(
      @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
      ServerWebExchange exchange) {
    return currentUser
        .session()
        .flatMap(session -> {
          requireStillValid(session);
          return streams.open(
              new StreamNotificationsUseCase.Command(
                  session.userId(), parse(lastEventId), session.expiresAt()));
        })
        .flatMap(stream -> write(exchange.getResponse(), stream));
  }

  /**
   * The default token validator accepts a token for a minute after its {@code exp}. A stream lives
   * until {@code exp}, so one that is already there would open and close at once: the client is
   * told to renew its token instead (ADR 0011). The rest of the API keeps the default.
   */
  private void requireStillValid(CurrentUser.Session session) {
    if (session.expiresAt() == null || !session.expiresAt().isAfter(clock.instant())) {
      throw new InvalidBearerTokenException("The token has expired");
    }
  }

  private static OptionalLong parse(String lastEventId) {
    if (lastEventId == null) {
      return OptionalLong.empty();
    }
    if (!LAST_EVENT_ID.matcher(lastEventId).matches()) {
      throw new InvalidValueException(
          "Last-Event-ID", "Last-Event-ID must be a non-negative integer of at most 18 digits");
    }
    return OptionalLong.of(Long.parseLong(lastEventId));
  }

  private Mono<Void> write(ServerHttpResponse response, OpenStream stream) {
    response.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
    response.getHeaders().setCacheControl(CacheControl.noCache());
    response.getHeaders().set("X-Accel-Buffering", "no");
    DataBufferFactory buffers = response.bufferFactory();
    // The stream is subscribed first, so the live source is already buffering when the opening
    // comment makes the server send the headers: a client that sees the stream open has missed
    // nothing that is published after that.
    Flux<String> frames =
        Flux.merge(stream.events().map(events::frame), Mono.fromSupplier(events::opened))
            // Whatever ends the stream, the client sees it end like any other end: no error event,
            // no half-written frame. It reconnects with its last id and the database has the rest.
            // The use case has already recorded why: the reason, the last cursor, the class.
            .onErrorResume(error -> Flux.empty());
    return response.writeAndFlushWith(frames.map(frame -> Mono.just(buffer(buffers, frame))));
  }

  private static DataBuffer buffer(DataBufferFactory buffers, String frame) {
    return buffers.wrap(frame.getBytes(StandardCharsets.UTF_8));
  }
}
