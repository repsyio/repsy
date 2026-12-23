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
package io.repsy.os.shared.backup.dumpers;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs a PostgreSQL client tool ({@code pg_dump}, {@code pg_restore}) as a process (RPS-2971). The
 * password goes in the environment ({@code PGPASSWORD}), never on the command line, and the output
 * of the tool is kept in {@code workDir} for the error message only.
 */
public class PostgresClientRunner {

  private static final int MAX_OUTPUT = 2000;

  /**
   * Runs {@code command} and waits for it at most {@code timeout}.
   *
   * @throws IOException when the tool cannot be started, fails or takes too long
   */
  public void run(
      final List<String> command,
      final Map<String, String> environment,
      final Duration timeout,
      final Path workDir)
      throws IOException {
    final var output = workDir.resolve("client-output.log");
    final var builder =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
    builder.environment().putAll(environment);
    final var process = builder.start();
    final var tool = Path.of(command.getFirst()).getFileName().toString();

    try {
      if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new IOException("%s did not finish in %s".formatted(tool, timeout));
      }
    } catch (final InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new InterruptedIOException(tool + " was interrupted");
    }

    if (process.exitValue() != 0) {
      throw new IOException(
          "%s failed with exit code %d: %s".formatted(tool, process.exitValue(), tailOf(output)));
    }
  }

  private static String tailOf(final Path output) throws IOException {
    final var text = Files.readString(output, StandardCharsets.UTF_8).strip();
    return text.length() <= MAX_OUTPUT ? text : text.substring(text.length() - MAX_OUTPUT);
  }
}
