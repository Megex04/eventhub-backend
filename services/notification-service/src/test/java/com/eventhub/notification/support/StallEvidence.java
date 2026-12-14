package com.eventhub.notification.support;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What to look at while a test class hangs while its context starts, taken at that moment because
 * it is gone afterwards: every thread with its whole stack (the main one first), the containers and
 * their resources, the logs and the alarms of RabbitMQ (memory and disk), the space Docker uses and
 * the free space of the disks. Each command has its own time limit, so gathering evidence cannot
 * hang in turn. Files go to {@code target/stall-evidence/<instant>/}.
 */
final class StallEvidence {

  private static final Logger log = LoggerFactory.getLogger(StallEvidence.class);
  private static final long COMMAND_SECONDS = 25;

  private StallEvidence() {}

  /** Writes the evidence and returns the folder. */
  static Path collect(String reason) {
    Path folder =
        Path.of("target", "stall-evidence", Instant.now().toString().replace(':', '-'))
            .toAbsolutePath();
    try {
      Files.createDirectories(folder);
      write(folder.resolve("reason.txt"), reason);
      write(folder.resolve("threads.txt"), threads());
      write(folder.resolve("disk.txt"), disks());
      for (String container : rabbitContainers()) {
        run(
            folder.resolve("rabbit-" + container + "-logs.txt"),
            List.of("docker", "logs", "--tail", "300", container));
        run(
            folder.resolve("rabbit-" + container + "-alarms.txt"),
            List.of("docker", "exec", container, "rabbitmq-diagnostics", "alarms"));
        run(
            folder.resolve("rabbit-" + container + "-memory.txt"),
            List.of("docker", "exec", container, "rabbitmq-diagnostics", "memory_breakdown", "-q"));
        run(
            folder.resolve("rabbit-" + container + "-connections.txt"),
            List.of(
                "docker",
                "exec",
                container,
                "rabbitmqctl",
                "list_connections",
                "name",
                "state",
                "channels"));
      }
      // Last, because they are the slowest (docker stats waits for a sample of every container).
      run(folder.resolve("docker-ps.txt"), List.of("docker", "ps", "-a", "--no-trunc"));
      run(folder.resolve("docker-system-df.txt"), List.of("docker", "system", "df"));
      run(folder.resolve("docker-stats.txt"), List.of("docker", "stats", "--no-stream"));
    } catch (IOException e) {
      log.error("Could not write the stall evidence: {}", e.toString());
    }
    return folder;
  }

  private static final int MAX_LOGGED = 3;
  private static final int MAX_CHARS = 90_000;
  private static final java.util.concurrent.atomic.AtomicInteger LOGGED =
      new java.util.concurrent.atomic.AtomicInteger();

  /**
   * The threads of the JVM in the log itself (CI only keeps the test reports, not the evidence
   * folders), at most {@value #MAX_LOGGED} times per JVM so that a cascade of stalled requests does
   * not flood it.
   */
  static void logThreads(String reason) {
    if (LOGGED.incrementAndGet() > MAX_LOGGED) {
      return;
    }
    String dump = threads();
    log.error(
        "STALL EVIDENCE ({}), {} threads:\n{}",
        reason,
        Thread.getAllStackTraces().size(),
        dump.length() > MAX_CHARS ? dump.substring(0, MAX_CHARS) + "\n[cut]" : dump);
  }

  /** Every thread, whole stack, the main one first. */
  private static String threads() {
    StringBuilder text = new StringBuilder();
    Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
    all.entrySet().stream()
        .sorted((a, b) ->
            Boolean.compare(
                !"main".equals(a.getKey().getName()), !"main".equals(b.getKey().getName())))
        .forEach(entry -> {
          Thread thread = entry.getKey();
          text.append('"')
              .append(thread.getName())
              .append("\" state=")
              .append(thread.getState())
              .append('\n');
          for (StackTraceElement frame : entry.getValue()) {
            text.append("    at ").append(frame).append('\n');
          }
          text.append('\n');
        });
    return text.toString();
  }

  private static String disks() {
    StringBuilder text = new StringBuilder();
    for (File root : File.listRoots()) {
      text.append(root)
          .append(" free=")
          .append(root.getFreeSpace() / (1024 * 1024))
          .append(" MiB usable=")
          .append(root.getUsableSpace() / (1024 * 1024))
          .append(" MiB total=")
          .append(root.getTotalSpace() / (1024 * 1024))
          .append(" MiB\n");
    }
    File here = new File(".").getAbsoluteFile();
    text.append("working directory ")
        .append(here)
        .append(" usable=")
        .append(here.getUsableSpace() / (1024 * 1024))
        .append(" MiB\n");
    Runtime runtime = Runtime.getRuntime();
    text.append("jvm heap used=")
        .append((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024))
        .append(" MiB max=")
        .append(runtime.maxMemory() / (1024 * 1024))
        .append(" MiB\n");
    return text.toString();
  }

  private static List<String> rabbitContainers() {
    String listed = output(List.of("docker", "ps", "-q", "--filter", "ancestor=rabbitmq:4"));
    return listed.lines().map(String::strip).filter(id -> !id.isEmpty()).toList();
  }

  private static void run(Path file, List<String> command) throws IOException {
    write(file, "$ " + String.join(" ", command) + "\n" + output(command));
  }

  private static String output(List<String> command) {
    try {
      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      boolean done = process.waitFor(COMMAND_SECONDS, TimeUnit.SECONDS);
      if (!done) {
        process.destroyForcibly();
        return "(no answer within " + COMMAND_SECONDS + " s)";
      }
      return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "(could not run: " + e + ")";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "(interrupted)";
    }
  }

  private static void write(Path file, String text) throws IOException {
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }
}
