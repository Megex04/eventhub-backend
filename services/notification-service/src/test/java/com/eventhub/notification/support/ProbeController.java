package com.eventhub.notification.support;

import com.eventhub.notification.application.port.in.TooManyStreamsException;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.NotificationNotFoundException;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Endpoints that exist only in tests, to provoke each kind of failure and to leave a log line. */
@RestController
@RequestMapping("/probe")
public class ProbeController {

  /** The logger the correlation tests listen to. */
  public static final String LOGGER = "probe";

  private static final Logger log = LoggerFactory.getLogger(LOGGER);

  @GetMapping("/ok")
  Mono<String> ok() {
    return Mono.just("ok");
  }

  @GetMapping(value = "/json", produces = MediaType.APPLICATION_JSON_VALUE)
  Mono<Map<String, String>> json() {
    return Mono.just(Map.of("status", "ok"));
  }

  @GetMapping("/log")
  Mono<String> logged() {
    return Mono.just("ok")
        .publishOn(reactor.core.scheduler.Schedulers.boundedElastic())
        .doOnNext(value -> log.info("probe-hit"))
        .publishOn(reactor.core.scheduler.Schedulers.parallel())
        .doOnNext(value -> log.info("probe-hit-after-a-thread-hop"));
  }

  @GetMapping("/boom")
  Mono<String> boom() {
    return Mono.error(new IllegalStateException("secret-internal-detail"));
  }

  /** A 401 is the job of the security chain: a controller that throws this has a bug. */
  @GetMapping("/stray-authentication")
  Mono<String> strayAuthentication() {
    return Mono.error(new BadCredentialsException("secret-credentials-detail"));
  }

  @GetMapping("/invalid")
  Mono<String> invalid() {
    return Mono.error(new InvalidValueException("page", "page must not be negative"));
  }

  @GetMapping("/missing")
  Mono<String> missing() {
    return Mono.error(new NotificationNotFoundException(UUID.randomUUID()));
  }

  @GetMapping("/streams")
  Mono<String> streams() {
    return Mono.error(new TooManyStreamsException(5));
  }

  @GetMapping("/uuid/{id}")
  Mono<String> uuid(@PathVariable UUID id) {
    return Mono.just(id.toString());
  }
}
