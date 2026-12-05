package com.eventhub.notification.support;

import com.eventhub.testsupport.TestTokens;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec;

/** The calls of the REST API, as the user whose token is sent. */
public final class Http {

  public static final String API = "/api/v1/notifications";

  private Http() {}

  public static ResponseSpec get(WebTestClient client, UUID user, String uri) {
    return client.get().uri(uri).headers(h -> h.setBearerAuth(TestTokens.forUser(user))).exchange();
  }

  public static ResponseSpec patch(WebTestClient client, UUID user, String uri) {
    return client
        .patch()
        .uri(uri)
        .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
        .exchange();
  }

  public static ResponseSpec patchWithBody(
      WebTestClient client, UUID user, String uri, String json) {
    return client
        .patch()
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(json)
        .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
        .exchange();
  }

  public static ResponseSpec post(WebTestClient client, UUID user, String uri) {
    return client
        .post()
        .uri(uri)
        .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
        .exchange();
  }

  public static ResponseSpec postWithBody(
      WebTestClient client, UUID user, String uri, String json) {
    return client
        .post()
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(json)
        .headers(h -> h.setBearerAuth(TestTokens.forUser(user)))
        .exchange();
  }

  public static String readUri(UUID notificationId) {
    return API + "/" + notificationId + "/read";
  }
}
