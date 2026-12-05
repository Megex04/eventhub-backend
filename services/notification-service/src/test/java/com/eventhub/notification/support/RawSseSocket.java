package com.eventhub.notification.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A client that talks HTTP by hand over a plain socket, so a test controls what the JDK client
 * hides: the size of the receive buffer (set before connecting, the only moment it counts), when it
 * reads, and how it leaves.
 */
public final class RawSseSocket implements AutoCloseable {

  private static final Pattern ID = Pattern.compile("(?m)^id: (\\d+)\\r?$");

  private static final String HEADERS_END =
      String.valueOf((char) 13) + (char) 10 + (char) 13 + (char) 10;

  private final Socket socket;
  private final ByteArrayOutputStream received = new ByteArrayOutputStream();

  private RawSseSocket(Socket socket) {
    this.socket = socket;
  }

  /** Connects and sends the request of the stream; nothing is read. */
  public static RawSseSocket open(int port, String token, int receiveBufferBytes) {
    try {
      Socket socket = new Socket();
      socket.setReceiveBufferSize(receiveBufferBytes);
      socket.connect(new InetSocketAddress("localhost", port), 5_000);
      RawSseSocket raw = new RawSseSocket(socket);
      raw.send(
          "GET /api/v1/notifications/stream HTTP/1.1\r\n"
              + "Host: localhost:"
              + port
              + "\r\n"
              + "Authorization: Bearer "
              + token
              + "\r\n"
              + "Accept: text/event-stream\r\n\r\n");
      return raw;
    } catch (IOException e) {
      throw new AssertionError("the raw stream could not be opened", e);
    }
  }

  /** What the system granted, which may differ from what was asked. */
  public int receiveBufferBytes() {
    try {
      return socket.getReceiveBufferSize();
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  private void send(String request) throws IOException {
    socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    socket.getOutputStream().flush();
  }

  /**
   * Waits for the headers of the response, which the server sends once it has subscribed to the
   * live source: what is published before that is not seen by this stream. Returns the status line.
   */
  public String awaitHeaders(int withinMillis) {
    try {
      socket.setSoTimeout(withinMillis);
      InputStream in = socket.getInputStream();
      byte[] chunk = new byte[1024];
      while (!received.toString(StandardCharsets.ISO_8859_1).contains(HEADERS_END)) {
        int read = in.read(chunk);
        if (read < 0) {
          throw new AssertionError("the server closed before sending the headers");
        }
        received.write(chunk, 0, read);
      }
      String head = received.toString(StandardCharsets.ISO_8859_1);
      return head.substring(0, head.indexOf(HEADERS_END));
    } catch (IOException e) {
      throw new AssertionError("the headers did not arrive", e);
    }
  }

  /**
   * Reads until the server ends the response (or {@code withinMillis} pass without a byte) and
   * returns the {@code id} of every event it carried, in order.
   */
  public List<Long> readCursorsUntilEnd(int withinMillis) {
    try {
      socket.setSoTimeout(withinMillis);
      InputStream in = socket.getInputStream();
      ByteArrayOutputStream all = received;
      byte[] chunk = new byte[8192];
      try {
        for (int read = in.read(chunk); read >= 0; read = in.read(chunk)) {
          all.write(chunk, 0, read);
          if (endsWithLastChunk(all.toByteArray())) {
            break;
          }
        }
      } catch (SocketTimeoutException e) {
        String text = all.toString(StandardCharsets.UTF_8);
        String tail =
            text.substring(Math.max(0, text.length() - 200))
                .chars()
                .mapToObj(c -> c < 32 ? "." : String.valueOf((char) c))
                .collect(java.util.stream.Collectors.joining());
        throw new AssertionError(
            "the server did not end the response within "
                + withinMillis
                + " ms; received "
                + all.size()
                + " bytes, ending in: "
                + tail,
            e);
      }
      Matcher found = ID.matcher(all.toString(StandardCharsets.UTF_8));
      List<Long> cursors = new ArrayList<>();
      while (found.find()) {
        cursors.add(Long.parseLong(found.group(1)));
      }
      return cursors;
    } catch (IOException e) {
      throw new AssertionError("the raw stream could not be read", e);
    }
  }

  /** The response is chunked: it ends with the empty chunk, whether or not the socket closes. */
  private static boolean endsWithLastChunk(byte[] bytes) {
    byte[] last = {13, 10, 48, 13, 10, 13, 10};
    if (bytes.length < last.length) {
      return false;
    }
    for (int i = 0; i < last.length; i++) {
      if (bytes[bytes.length - last.length + i] != last[i]) {
        return false;
      }
    }
    return true;
  }

  @Override
  public void close() {
    try {
      socket.close();
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }
}
