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
package io.repsy.os.shared.backup;

import io.repsy.os.shared.backup.dumpers.PostgresClientRunner;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Runs {@code pg_dump} and {@code pg_restore} inside the PostgreSQL container of a test (RPS-2971):
 * a client must be of the server's major version or newer, and the machine that runs the tests may
 * have none, or an older one. The image of the application carries the PostgreSQL 18 client.
 *
 * <p>It rewrites only what differs inside the container (the host and port, and the paths of the
 * dump, which it copies in and out) and keeps every other argument of the application.
 */
class ContainerPostgresClientRunner extends PostgresClientRunner {

  private static final String CONTAINER_DIR = "/tmp/";
  private static final String FILE_OPTION = "--file=";

  private final PostgreSQLContainer<?> container;

  ContainerPostgresClientRunner(final PostgreSQLContainer<?> container) {
    this.container = container;
  }

  @Override
  public void run(
      final List<String> command,
      final Map<String, String> environment,
      final Duration timeout,
      final Path workDir)
      throws IOException {
    final var inContainer = new ArrayList<String>();
    inContainer.add("env");
    environment.forEach((name, value) -> inContainer.add(name + "=" + value));
    inContainer.add(Path.of(command.getFirst()).getFileName().toString());
    Path output = null;

    for (final var argument : command.subList(1, command.size())) {
      if (argument.startsWith("--host=")) {
        inContainer.add("--host=localhost");
      } else if (argument.startsWith("--port=")) {
        inContainer.add("--port=5432");
      } else if (argument.startsWith(FILE_OPTION)) {
        output = Path.of(argument.substring(FILE_OPTION.length()));
        inContainer.add(FILE_OPTION + CONTAINER_DIR + output.getFileName());
      } else if (argument.startsWith("/")) {
        this.container.copyFileToContainer(
            MountableFile.forHostPath(argument), CONTAINER_DIR + Path.of(argument).getFileName());
        inContainer.add(CONTAINER_DIR + Path.of(argument).getFileName());
      } else {
        inContainer.add(argument);
      }
    }

    final Container.ExecResult result;

    try {
      result = this.container.execInContainer(inContainer.toArray(String[]::new));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }

    if (result.getExitCode() != 0) {
      throw new IOException(
          "%s failed with exit code %d: %s"
              .formatted(
                  inContainer.get(environment.size() + 1),
                  result.getExitCode(),
                  result.getStderr()));
    }

    if (output != null) {
      this.container.copyFileFromContainer(CONTAINER_DIR + output.getFileName(), output.toString());
    }
  }
}
