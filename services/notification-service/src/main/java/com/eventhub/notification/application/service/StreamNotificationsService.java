package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.in.OpenStream;
import com.eventhub.notification.application.port.in.StreamEvent;
import com.eventhub.notification.application.port.in.StreamNotificationsUseCase;
import com.eventhub.notification.application.port.in.StreamOverflowException;
import com.eventhub.notification.application.port.out.NotificationBroadcaster;
import com.eventhub.notification.application.port.out.NotificationRepository;
import com.eventhub.notification.application.port.out.StreamClosures;
import com.eventhub.notification.application.port.out.StreamSlots;
import com.eventhub.notification.application.port.out.StreamSlots.Slot;
import com.eventhub.notification.application.stream.StreamCloseReason;
import com.eventhub.notification.domain.InvalidValueException;
import com.eventhub.notification.domain.Notification;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;

/**
 * The resumable stream. For each subscription it does, in this order:
 *
 * <ol>
 *   <li>subscribes to the live source and starts buffering it (bounded);
 *   <li>replays from the database what follows {@code Last-Event-ID}, in pages, until a short page
 *       says nothing is left;
 *   <li>drains the live buffer, discarding every element whose cursor is not greater than the last
 *       one sent.
 * </ol>
 *
 * Step 1 comes before step 2 and the publisher publishes only after the row is committed, so a
 * notification is either in the replay, or in the live buffer, or in both (and then the cursor
 * filter drops the second copy): none is lost and none is sent twice. A buffer that overflows
 * closes the stream instead of dropping silently; the client reconnects and the database fills the
 * gap.
 */
public class StreamNotificationsService implements StreamNotificationsUseCase {

  private final NotificationRepository repository;
  private final NotificationBroadcaster broadcaster;
  private final StreamSlots slots;
  private final StreamPolicy policy;
  private final Clock clock;
  private final StreamClosures closures;

  public StreamNotificationsService(
      NotificationRepository repository,
      NotificationBroadcaster broadcaster,
      StreamSlots slots,
      StreamPolicy policy,
      Clock clock,
      StreamClosures closures) {
    this.repository = repository;
    this.broadcaster = broadcaster;
    this.slots = slots;
    this.policy = policy;
    this.clock = clock;
    this.closures = closures;
  }

  /** The slot is taken here, before any stream exists: over the limit this Mono fails. */
  @Override
  public Mono<OpenStream> open(Command command) {
    return Mono.defer(() -> {
      validate(command);
      return slots.acquire(command.userId()).map(slot -> new HeldStream(command, slot));
    });
  }

  private static void validate(Command command) {
    if (command.lastEventId().isPresent() && command.lastEventId().getAsLong() < 0) {
      throw new InvalidValueException("lastEventId", "Last-Event-ID must not be negative");
    }
  }

  /**
   * A stream and the slot it holds; the slot is freed however the stream ends, or on close(). If
   * nobody subscribes to the events within {@code subscribeWithin} (the response was never
   * written), a guard gives the slot back; subscribing cancels the guard.
   */
  private final class HeldStream implements OpenStream {

    private final Command command;
    private final Slot slot;
    private final Disposable unsubscribedGuard;
    private final AtomicLong lastSent = new AtomicLong();
    private final AtomicBoolean reported = new AtomicBoolean();
    private final AtomicReference<StreamCloseReason> reason = new AtomicReference<>();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    private HeldStream(Command command, Slot slot) {
      this.command = command;
      this.slot = slot;
      this.unsubscribedGuard =
          Mono.delay(policy.subscribeWithin())
              .subscribe(tick -> {
                slot.release();
                report(StreamCloseReason.SUBSCRIBE_TIMEOUT);
              });
    }

    @Override
    public Flux<StreamEvent> events() {
      return Flux.defer(
              () -> {
                unsubscribedGuard.dispose();
                return build();
              })
          .doOnError(this::failed)
          .doFinally(signal -> {
            slot.release();
            report(reasonOf(signal));
          });
    }

    @Override
    public void close() {
      unsubscribedGuard.dispose();
      slot.release();
      report(StreamCloseReason.CLIENT_DISCONNECT);
    }

    /** An overflow is the client's doing and has its own reason; any other failure is an error. */
    private void failed(Throwable error) {
      failure.set(error);
      reason.compareAndSet(
          null,
          error instanceof StreamOverflowException
              ? StreamCloseReason.OVERFLOW
              : StreamCloseReason.ERROR);
    }

    /** A reason set while the stream ran wins; otherwise a cancellation is the client leaving. */
    private StreamCloseReason reasonOf(SignalType signal) {
      StreamCloseReason known = reason.get();
      if (known != null) {
        return known;
      }
      return signal == SignalType.CANCEL
          ? StreamCloseReason.CLIENT_DISCONNECT
          : StreamCloseReason.ERROR;
    }

    /** Once per stream, whatever combination of close, cancel and timeout happens. */
    private void report(StreamCloseReason closedFor) {
      if (!reported.compareAndSet(false, true)) {
        return;
      }
      long last = lastSent.get();
      closures.closed(
          new StreamClosures.Closure(
              closedFor,
              last == 0 ? OptionalLong.empty() : OptionalLong.of(last),
              Optional.ofNullable(failure.get()).map(error -> error.getClass())));
    }

    private Flux<StreamEvent> build() {
      LiveBuffer live = LiveBuffer.start(broadcaster.subscribe(command.userId()), policy);
      Flux<StreamEvent> notifications =
          replay(command)
              .concatWith(Flux.defer(() -> live.drain(lastSent)))
              .doOnNext(notification -> lastSent.accumulateAndGet(notification.cursor(), Math::max))
              .map(StreamEvent.NotificationEvent::new);
      Sinks.Empty<Void> ended = Sinks.empty();
      // Only a completion, never a failure: a failure must reach the client as the error it is.
      Sinks.Empty<Void> completed = Sinks.empty();
      Flux<StreamEvent> heartbeats =
          Flux.interval(policy.heartbeatInterval())
              .map(tick -> (StreamEvent) new StreamEvent.Heartbeat())
              // A client that is not reading must not be failed by a heartbeat it cannot take: the
              // missed ones are simply not needed, and the notification buffer decides its fate.
              .onBackpressureDrop()
              .takeUntilOther(ended.asMono());
      // Prefetch 1: the pipeline holds at most one notification beyond the bounded live buffer,
      // so the capacity means what it says (the default of 32 would hide most of an overflow).
      return Flux.<StreamEvent>merge(
              1,
              notifications
                  .cast(StreamEvent.class)
                  // The live source completes only when the service stops (its fan-out is closed).
                  .doOnComplete(() -> {
                    reason.compareAndSet(null, StreamCloseReason.SHUTDOWN);
                    completed.tryEmitEmpty();
                  })
                  .doOnTerminate(ended::tryEmitEmpty),
              heartbeats,
              live.overflow())
          // On the composed flow, not on one source: whichever source does not complete (the
          // overflow signal never does unless the buffer fills) must not keep the stream open.
          .takeUntilOther(completed.asMono())
          .takeUntilOther(
              Mono.delay(untilTokenExpires())
                  .doOnNext(tick -> reason.compareAndSet(null, StreamCloseReason.TOKEN_EXPIRED)))
          .doFinally(signal -> live.close());
    }

    private Duration untilTokenExpires() {
      Duration left = Duration.between(clock.instant(), command.tokenExpiresAt());
      return left.isNegative() ? Duration.ZERO : left;
    }
  }

  /** Nothing to replay without a Last-Event-ID: only what arrives from now on. */
  private Flux<Notification> replay(Command command) {
    OptionalLong lastEventId = command.lastEventId();
    return lastEventId.isPresent()
        ? pagesAfter(command.userId(), lastEventId.getAsLong())
        : Flux.empty();
  }

  /** Reads page after page; a page shorter than the page size is the last one. */
  private Flux<Notification> pagesAfter(UUID userId, long afterCursor) {
    return repository
        .findAfter(userId, afterCursor, policy.resumePageSize())
        .collectList()
        .flatMapMany(page -> {
          Flux<Notification> current = Flux.fromIterable(page);
          if (page.size() < policy.resumePageSize()) {
            return current;
          }
          long last = page.get(page.size() - 1).cursor();
          return current.concatWith(Flux.defer(() -> pagesAfter(userId, last)));
        });
  }

  /**
   * The live source, subscribed and buffering from the moment it is created. The buffer is bounded:
   * when it is full the overflow is signalled and the stream ends.
   */
  private static final class LiveBuffer {

    private final Sinks.Many<Notification> buffer;
    private final Sinks.One<Throwable> overflow = Sinks.one();
    private final Disposable subscription;

    private LiveBuffer(Flux<Notification> source, int capacity) {
      this.buffer = Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(capacity));
      this.subscription =
          source.subscribe(
              notification -> offer(notification, capacity),
              error -> buffer.tryEmitError(error),
              () -> buffer.tryEmitComplete());
    }

    static LiveBuffer start(Flux<Notification> source, StreamPolicy policy) {
      return new LiveBuffer(source, policy.liveBufferCapacity());
    }

    private void offer(Notification notification, int capacity) {
      Sinks.EmitResult result = buffer.tryEmitNext(notification);
      // Before the stream starts draining, a full unicast buffer reports FAIL_ZERO_SUBSCRIBER.
      if (result == Sinks.EmitResult.FAIL_OVERFLOW
          || result == Sinks.EmitResult.FAIL_ZERO_SUBSCRIBER) {
        overflow.tryEmitValue(new StreamOverflowException(capacity));
      }
    }

    /** What was buffered and what comes next, minus whatever was already sent. */
    Flux<Notification> drain(AtomicLong lastSent) {
      return buffer.asFlux().filter(notification -> notification.cursor() > lastSent.get());
    }

    /**
     * Errors the stream as soon as the buffer overflows, even while the replay is still running.
     */
    Flux<StreamEvent> overflow() {
      return overflow.asMono().<StreamEvent>flatMap(Mono::error).flux();
    }

    void close() {
      subscription.dispose();
      buffer.tryEmitComplete();
    }
  }
}
