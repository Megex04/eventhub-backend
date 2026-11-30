package com.eventhub.notification.support;

import com.eventhub.contracttesting.ResponseConformance;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec;

/**
 * Checks what the service answered against {@code contracts/openapi/notification-api.yaml}: the
 * status is declared for the operation, and content type, headers and body match, with no property
 * the schema does not declare (the free {@code payload} excepted).
 */
public final class Conformance {

  public static final ResponseConformance CONTRACT =
      ResponseConformance.forContract("notification-api.yaml").rejectingUndeclaredProperties();

  private Conformance() {}

  /** Expects the status, checks the exchange against the contract and returns the body. */
  public static String conforms(ResponseSpec response, int status) {
    EntityExchangeResult<String> result =
        response.expectStatus().isEqualTo(status).expectBody(String.class).returnResult();
    Map<String, List<String>> headers =
        new LinkedHashMap<>(result.getResponseHeaders().asMultiValueMap());
    CONTRACT.assertConforms(
        result.getMethod().name(),
        result.getUrl().getRawPath(),
        status,
        headers,
        result.getResponseBody());
    return result.getResponseBody();
  }
}
