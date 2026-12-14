/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.scanner.trivy.services;

import io.repsy.scanner.trivy.errors.TrivyScanException;
import io.repsy.scanner.trivy.errors.TrivyTimeoutException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ProcessTrivyCommandRunner implements TrivyCommandRunner {

  private static final int MAX_ERROR_MESSAGE_LENGTH = 1900;
  private static final String TRUNCATION_SUFFIX = "... [truncated]";
  // Only the start of stderr is read: more than an error message holds, and enough for the log.
  private static final int MAX_STDERR_BYTES = 64 * 1024;

  // Both streams go to files: trivy never blocks on a full pipe, whatever the threads of this JVM
  // do
  // (RPS-2836), and the size of its output does not count against the heap (RPS-2889).
  @Override
  public void run(final List<String> command, final long timeoutSeconds, final Path stdout) {
    final var stderr = createStderrFile();

    try {
      final var process = start(command, stdout, stderr);

      if (!waitForProcess(process, timeoutSeconds)) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        logStderr(readStart(stderr));

        throw new TrivyTimeoutException("Trivy scan timed out after " + timeoutSeconds + "s");
      }

      final var errors = readStart(stderr);
      logStderr(errors);

      if (process.exitValue() != 0) {
        throw new TrivyScanException(
            truncate("trivy exited with code " + process.exitValue() + ": " + errors));
      }
    } finally {
      deleteQuietly(stderr);
    }
  }

  private static Process start(final List<String> command, final Path stdout, final Path stderr) {
    try {
      return new ProcessBuilder(command)
          .redirectOutput(stdout.toFile())
          .redirectError(stderr.toFile())
          .start();
    } catch (final IOException exception) {
      throw new TrivyScanException("Failed to start trivy process", exception);
    }
  }

  private static Path createStderrFile() {
    try {
      return Files.createTempFile("trivy-stderr-", ".log");
    } catch (final IOException exception) {
      throw new TrivyScanException("Failed to create a file for the trivy output", exception);
    }
  }

  private static void logStderr(final String stderr) {
    if (StringUtils.isNotBlank(stderr)) {
      log.debug("trivy stderr output: {}", stderr);
    }
  }

  private static boolean waitForProcess(final Process process, final long timeoutSeconds) {
    try {
      return process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
    } catch (final InterruptedException exception) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
      throw new TrivyScanException("Interrupted while waiting for trivy", exception);
    }
  }

  private static String readStart(final Path file) {
    try (var input = Files.newInputStream(file)) {
      return new String(input.readNBytes(MAX_STDERR_BYTES), StandardCharsets.UTF_8);
    } catch (final IOException exception) {
      throw new TrivyScanException("Failed to read trivy process output", exception);
    }
  }

  private static void deleteQuietly(final Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (final IOException exception) {
      log.warn("Failed to delete temporary file {}", path, exception);
    }
  }

  private static String truncate(final String message) {
    if (message.length() <= MAX_ERROR_MESSAGE_LENGTH) {
      return message;
    }

    return message.substring(0, MAX_ERROR_MESSAGE_LENGTH) + TRUNCATION_SUFFIX;
  }
}
