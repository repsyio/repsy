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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;

@DisabledOnOs(WINDOWS)
@DisplayName("PostgreSQL client runner (RPS-2971)")
class PostgresClientRunnerTest {

  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final PostgresClientRunner runner = new PostgresClientRunner();

  @TempDir private Path dir;

  @Test
  @DisplayName("runs the tool with the given environment")
  void runs() {
    assertThatCode(
            () ->
                this.runner.run(
                    List.of("sh", "-c", "test \"$PGPASSWORD\" = pw"),
                    Map.of("PGPASSWORD", "pw"),
                    TIMEOUT,
                    this.dir))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("reports the exit code and the end of the output of a failed tool")
  void reportsFailure() {
    assertThatThrownBy(
            () ->
                this.runner.run(
                    List.of("sh", "-c", "echo 'relation already exists'; exit 3"),
                    Map.of(),
                    TIMEOUT,
                    this.dir))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("sh failed with exit code 3")
        .hasMessageContaining("relation already exists");
  }

  @Test
  @DisplayName("stops a tool that takes too long")
  void stopsOnTimeout() {
    assertThatThrownBy(
            () ->
                this.runner.run(
                    List.of("sh", "-c", "exec sleep 30"),
                    Map.of(),
                    Duration.ofMillis(200),
                    this.dir))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("did not finish");
  }

  @Test
  @DisplayName("fails when the tool is missing")
  void missingTool() {
    assertThatThrownBy(
            () ->
                this.runner.run(
                    List.of(this.dir.resolve("no-pg_dump").toString()),
                    Map.of(),
                    TIMEOUT,
                    this.dir))
        .isInstanceOf(IOException.class);
  }
}
