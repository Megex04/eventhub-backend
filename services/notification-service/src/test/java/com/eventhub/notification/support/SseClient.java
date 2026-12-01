package com.eventhub.notification.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * A raw server-sent events client: the real HTTP stack and the lines exactly as the server wrote
 * them, which is what a format test needs. Reads block, so a test using it carries a timeout.
 */
public final class SseClient implements AutoCloseable {

  /** One event as the client read it: the fields, and every raw line it was made of. */
  public record Event(
      String id, String event, List<String> data, String comment, List<String> lines) {

    public boolean isNotification() {
      return "notification".equals(event);
    }

    public boolean isComment() {
      return comment != null;
    }

    /** The data field, which a notification writes in one line. */
    public String singleData() {
      if (data.size() != 1) {
        throw new AssertionError(
            "expected one data line but there were " + data.size() + ": " + lines);
      }
      return data.getFirst();
    }
  }

  /** The longest a read waits: well over any heartbeat the tests use, far below a hung build. */
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final ExecutorService READER = Executors.newVirtualThreadPerTaskExecutor();

  private final HttpResponse<Stream<String>> response;
  private final Iterator<String> lines;

  private SseClient(HttpResponse<Stream<String>> response) {
    this.response = response;
    this.lines = response.body().iterator();
  }

  /** Opens {@code GET /api/v1/notifications/stream} with the given token and extra headers. */
  public static SseClient open(int port, String token, Map<String, String> headers) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/api/v1/notifications/stream"))
            .GET();
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    Map<String, String> all = new LinkedHashMap<>(Map.of("Accept", "text/event-stream"));
    all.putAll(headers);
    all.forEach(request::header);
    try {
      return new SseClient(HTTP.send(request.build(), HttpResponse.BodyHandlers.ofLines()));
    } catch (IOException e) {
      throw new AssertionError("the stream could not be opened", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted while opening the stream", e);
    }
  }

  public static SseClient open(int port, String token) {
    return open(port, token, Map.of());
  }

  public static SseClient resuming(int port, String token, long lastEventId) {
    return open(port, token, Map.of("Last-Event-ID", Long.toString(lastEventId)));
  }

  public int status() {
    return response.statusCode();
  }

  public HttpHeaders headers() {
    return response.headers();
  }

  /** What is left of a response that is not a stream (an error): all its lines. */
  public String body() {
    StringBuilder body = new StringBuilder();
    lines.forEachRemaining(body::append);
    return body.toString();
  }

  /**
   * Blocks until the next complete event (comments included); null when the stream has ended. It
   * waits at most {@link #READ_TIMEOUT}: a stream that should have ended, or should have said
   * something, and does not, fails the test instead of hanging it.
   */
  public Event next() {
    Future<Event> read = READER.submit(this::readNext);
    try {
      return read.get(READ_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      read.cancel(true);
      close();
      throw new AssertionError("The stream said nothing for " + READ_TIMEOUT, e);
    } catch (ExecutionException e) {
      throw new AssertionError("The stream could not be read", e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("Interrupted while reading the stream", e);
    }
  }

  private Event readNext() {
    List<String> raw = new ArrayList<>();
    while (lines.hasNext()) {
      String line = lines.next();
      if (line.isEmpty()) {
        if (!raw.isEmpty()) {
          return parse(raw);
        }
        continue;
      }
      raw.add(line);
    }
    return raw.isEmpty() ? null : parse(raw);
  }

  /** The next {@code count} notifications, skipping heartbeats; fails if the stream ends first. */
  public List<Event> nextNotifications(int count) {
    List<Event> found = new ArrayList<>();
    while (found.size() < count) {
      Event event = next();
      if (event == null) {
        throw new AssertionError(
            "the stream ended after " + found.size() + " of " + count + " notifications");
      }
      if (event.isNotification()) {
        found.add(event);
      }
    }
    return found;
  }

  private static Event parse(List<String> raw) {
    String id = null;
    String event = null;
    String comment = null;
    List<String> data = new ArrayList<>();
    for (String line : raw) {
      if (line.startsWith(":")) {
        comment = value(line.substring(1));
      } else if (line.startsWith("id:")) {
        id = value(line.substring(3));
      } else if (line.startsWith("event:")) {
        event = value(line.substring(6));
      } else if (line.startsWith("data:")) {
        data.add(value(line.substring(5)));
      }
    }
    return new Event(id, event, List.copyOf(data), comment, List.copyOf(raw));
  }

  /** The SSE rule: one space after the colon, if there is one, is not part of the value. */
  private static String value(String afterColon) {
    return afterColon.startsWith(" ") ? afterColon.substring(1) : afterColon;
  }

  @Override
  public void close() {
    response.body().close();
  }
}
