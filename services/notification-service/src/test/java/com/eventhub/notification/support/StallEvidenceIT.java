package com.eventhub.notification.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The evidence of a hung start, taken for real: it asks Docker, so it belongs with the integration
 * tests (it takes a few tens of seconds when containers are running).
 */
class StallEvidenceIT {

  @Test
  void should_write_the_threads_the_disks_and_the_docker_state_when_the_evidence_is_taken()
      throws Exception {
    Path folder = StallEvidence.collect("test of the evidence");

    assertThat(Files.readString(folder.resolve("threads.txt")))
        .contains("\"main\"")
        .contains("    at ");
    assertThat(Files.readString(folder.resolve("disk.txt"))).contains("free=").contains("jvm heap");
    assertThat(folder.resolve("docker-ps.txt")).exists();
    assertThat(folder.resolve("docker-system-df.txt")).exists();
    assertThat(Files.readString(folder.resolve("reason.txt"))).isEqualTo("test of the evidence");
  }
}
