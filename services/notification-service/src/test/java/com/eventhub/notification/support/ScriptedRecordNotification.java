package com.eventhub.notification.support;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Mono;

/**
 * The real use case with a script on top, by message id: fail every time, fail the first n times,
 * or never answer. It counts how many times each message reached the use case, which is how a test
 * knows how many attempts the binder made. A message without a script goes straight to the real
 * one.
 */
public final class ScriptedRecordNotification implements RecordNotificationUseCase {

  private final RecordNotificationUseCase real;
  private final Map<String, Integer> failures = new ConcurrentHashMap<>();
  private final Map<String, Boolean> hangs = new ConcurrentHashMap<>();
  private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

  public ScriptedRecordNotification(RecordNotificationUseCase real) {
    this.real = real;
  }

  public void failAlways(String messageId) {
    failures.put(messageId, Integer.MAX_VALUE);
  }

  public void failTimes(String messageId, int times) {
    failures.put(messageId, times);
  }

  public void hang(String messageId) {
    hangs.put(messageId, true);
  }

  public int attempts(String messageId) {
    AtomicInteger count = attempts.get(messageId);
    return count == null ? 0 : count.get();
  }

  public void reset() {
    failures.clear();
    hangs.clear();
    attempts.clear();
  }

  @Override
  public Mono<Result> record(Command command) {
    int attempt =
        attempts.computeIfAbsent(command.messageId(), id -> new AtomicInteger()).incrementAndGet();
    if (hangs.containsKey(command.messageId())) {
      return Mono.never();
    }
    if (attempt <= failures.getOrDefault(command.messageId(), 0)) {
      return Mono.error(new IllegalStateException("scripted failure"));
    }
    return real.record(command);
  }
}
