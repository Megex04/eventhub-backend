package com.eventhub.contracttesting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class OpenApiContractsTest {

  @Test
  void should_load_a_contract_by_file_name_when_it_exists() {
    assertThat(OpenApiContracts.validatorFor("booking-api.yaml")).isNotNull();
    assertThat(OpenApiContracts.validatorFor("catalog-api.yaml")).isNotNull();
  }

  @Test
  void should_keep_rejecting_undeclared_properties_when_the_validator_is_built_for_a_service() {
    // catalog and booking rely on this; only ResponseConformance turns it off, to do it itself.
    var report =
        OpenApiContracts.validatorFor("notification-api.yaml")
            .validateResponse(
                "/api/v1/notifications/unread-count",
                com.atlassian.oai.validator.model.Request.Method.GET,
                com.atlassian.oai.validator.model.SimpleResponse.Builder.ok()
                    .withContentType("application/json")
                    .withBody("{\"count\":3,\"extra\":1}")
                    .build());

    assertThat(report.hasErrors()).isTrue();
  }

  @Test
  void should_fail_when_the_contract_does_not_exist() {
    assertThatThrownBy(() -> OpenApiContracts.validatorFor("missing-api.yaml"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("missing-api.yaml");
  }
}
