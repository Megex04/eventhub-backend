package com.eventhub.notification.support;

import com.eventhub.testsupport.TestTokens;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient.RequestHeadersSpec;
import org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec;

/** The calls of the REST API, as the user whose token is sent. */
public final class Http {

  public static final String API = "/api/v1/notifications";

  private Http() {}

  public static ResponseSpec get(WebTestClient client, UUID user, String uri) {
    return send(
        client.get().uri(uri).headers(h -> h.setBearerAuth(TestTokens.forUser(user))),
        "GET " + uri);
  }

  public static ResponseSpec patch(WebTestClient client, UUID user, String uri) {
    return send(
        client.patch().uri(uri).headers(h -> h.setBearerAuth(TestTokens.forUser(user))),
        "PATCH " + uri);
  }

  public static ResponseSpec patchWithBody(
      WebTestClient client, UUID user, String uri, String json) {
    return send(
        client
            .patch()
            .uri(uri)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(json)
            .headers(h -> h.setBearerAuth(TestTokens.forUser(user))),
        "PATCH " + uri);
  }

  public static ResponseSpec post(WebTestClient client, UUID user, String uri) {
    return send(
        client.post().uri(uri).headers(h -> h.setBearerAuth(TestTokens.forUser(user))),
        "POST " + uri);
  }

  public static ResponseSpec postWithBody(
      WebTestClient client, UUID user, String uri, String json) {
    return send(
        client
            .post()
            .uri(uri)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(json)
            .headers(h -> h.setBearerAuth(TestTokens.forUser(user))),
        "POST " + uri);
  }

  /**
   * Sends the request; if the client gives up waiting (the 5 s of a blocking read), the threads of
   * the JVM are written to the log before the failure goes on, because afterwards the evidence is
   * gone. Diagnostic of the stalled requests seen only in CI.
   */
  private static ResponseSpec send(RequestHeadersSpec<?> request, String what) {
    try {
      return request.exchange();
    } catch (IllegalStateException timeout) {
      if (String.valueOf(timeout.getMessage()).startsWith("Timeout on blocking read")) {
        StallEvidence.logThreads("no answer to " + what);
      }
      throw timeout;
    }
  }

  public static String readUri(UUID notificationId) {
    return API + "/" + notificationId + "/read";
  }
}
