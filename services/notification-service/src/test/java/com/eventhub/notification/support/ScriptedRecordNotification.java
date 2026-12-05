package com.eventhub.notification.support;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Mono;

/**
 * The real use case with a script on top, by message id: fail every time, fail the first n times,
 * fail after the work is done (the case of a process that dies between the commit and the
 * acknowledgement), never answer, or wait for a gate. It also counts how many times each message
 * reached the use case (which is how a test knows how many attempts the binder made) and how many
 * calls overlapped at most (which is how a test knows how many threads consume). A message without
 * a script goes straight to the real one.
 */
public final class ScriptedRecordNotification implements RecordNotificationUseCase {

  private final RecordNotificationUseCase real;
  private final Map<String, Integer> failures = new ConcurrentHashMap<>();
  private final Map<String, Integer> failuresAfterWork = new ConcurrentHashMap<>();
  private final Map<String, Boolean> hangs = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<Void>> gates = new ConcurrentHashMap<>();
  private final Map<String, CountDownLatch> entered = new ConcurrentHashMap<>();
  private final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
  private final AtomicInteger running = new AtomicInteger();
  private final AtomicInteger mostRunning = new AtomicInteger();
  private volatile Duration slowness = Duration.ZERO;

  public ScriptedRecordNotification(RecordNotificationUseCase real) {
    this.real = real;
  }

  public void failAlways(String messageId) {
    failures.put(messageId, Integer.MAX_VALUE);
  }

  public void failTimes(String messageId, int times) {
    failures.put(messageId, times);
  }

  /** The use case does its work (the row is stored, the stream is told) and then fails. */
  public void failAfterTheWork(String messageId, int times) {
    failuresAfterWork.put(messageId, times);
  }

  public void hang(String messageId) {
    hangs.put(messageId, true);
  }

  /** The message waits, without blocking a thread, until the gate is completed. */
  public CompletableFuture<Void> holdAtTheGate(String messageId) {
    CompletableFuture<Void> gate = new CompletableFuture<>();
    gates.put(messageId, gate);
    entered.put(messageId, new CountDownLatch(1));
    return gate;
  }

  /** Counted down when the held message reaches the use case, so a test knows it is in flight. */
  public CountDownLatch enteredTheUseCase(String messageId) {
    return entered.get(messageId);
  }

  /** Every call takes at least this long, so that overlapping consumers would overlap. */
  public void beSlow(Duration duration) {
    this.slowness = duration;
  }

  public int attempts(String messageId) {
    AtomicInteger count = attempts.get(messageId);
    return count == null ? 0 : count.get();
  }

  /** The most calls that were ever running at the same time. */
  public int mostConcurrentCalls() {
    return mostRunning.get();
  }

  public void reset() {
    failures.clear();
    failuresAfterWork.clear();
    hangs.clear();
    gates.clear();
    entered.clear();
    attempts.clear();
    running.set(0);
    mostRunning.set(0);
    slowness = Duration.ZERO;
  }

  @Override
  public Mono<Result> record(Command command) {
    String id = command.messageId();
    int attempt = attempts.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
    if (hangs.containsKey(id)) {
      return Mono.never();
    }
    if (attempt <= failures.getOrDefault(id, 0)) {
      return Mono.error(new IllegalStateException("scripted failure"));
    }
    return Mono.defer(() -> counted(command, attempt));
  }

  private Mono<Result> counted(Command command, int attempt) {
    String id = command.messageId();
    int now = running.incrementAndGet();
    mostRunning.accumulateAndGet(now, Math::max);
    CompletableFuture<Void> gate = gates.get(id);
    CountDownLatch latch = entered.get(id);
    if (latch != null) {
      latch.countDown();
    }
    Mono<Void> waiting = gate == null ? Mono.empty() : Mono.fromFuture(gate);
    Mono<Result> work =
        waiting
            .then(Mono.defer(() -> real.record(command)))
            .delayUntil(result -> Mono.delay(slowness).then())
            .flatMap(result ->
                attempt <= failuresAfterWork.getOrDefault(id, 0)
                    ? Mono.<Result>error(
                        new IllegalStateException("scripted failure after the work"))
                    : Mono.just(result));
    return work.doFinally(signal -> running.decrementAndGet());
  }
}
