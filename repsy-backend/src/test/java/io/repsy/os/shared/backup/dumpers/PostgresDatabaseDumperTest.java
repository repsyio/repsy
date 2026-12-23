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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.os.shared.backup.configs.BackupProperties;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("PostgreSQL dump and restore commands (RPS-2971)")
class PostgresDatabaseDumperTest {

  private static final BackupProperties.Postgres TOOLS =
      new BackupProperties.Postgres("pg_dump", "pg_restore", Duration.ofMinutes(5));

  @TempDir private Path dir;

  @Test
  @DisplayName("reads host, port, database and sslmode from the JDBC URL")
  void parsesTheUrl() {
    final var connection =
        PostgresDatabaseDumper.Connection.parse(
            "jdbc:postgresql://db.internal:6543/repsy?sslmode=require&appName=x", "repsy", "pw");

    assertThat(connection.host()).isEqualTo("db.internal");
    assertThat(connection.port()).isEqualTo(6543);
    assertThat(connection.database()).isEqualTo("repsy");
    assertThat(connection.sslMode()).isEqualTo("require");
    assertThat(connection.environment())
        .containsEntry("PGPASSWORD", "pw")
        .containsEntry("PGSSLMODE", "require");
    assertThat(connection.toString()).doesNotContain("pw");
  }

  @Test
  @DisplayName("takes the default port and passes no user or password it was not given")
  void defaults() {
    final var connection =
        PostgresDatabaseDumper.Connection.parse("jdbc:postgresql://db/repsy?ssl=true", null, null);

    assertThat(connection.port()).isEqualTo(5432);
    assertThat(connection.sslMode()).isNull();
    assertThat(connection.environment()).isEmpty();
    assertThat(connection.arguments())
        .containsExactly("--host=db", "--port=5432", "--dbname=repsy", "--no-password");
  }

  @Test
  @DisplayName("refuses a URL without a host or a database")
  void refusesOtherUrls() {
    assertThatThrownBy(
            () -> PostgresDatabaseDumper.Connection.parse("jdbc:h2:mem:repsy", "sa", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> PostgresDatabaseDumper.Connection.parse("jdbc:postgresql://db/", "u", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("dumps and restores with the client tools, the password in the environment only")
  void runsTheTools() throws IOException {
    final var runner = new RecordingRunner();
    final var dumper =
        new PostgresDatabaseDumper(
            PostgresDatabaseDumper.Connection.parse(
                "jdbc:postgresql://db:5432/repsy", "repsy", "secret-pw"),
            TOOLS,
            runner);
    final var file = this.dir.resolve("dump");

    assertThat(dumper.dialect()).isEqualTo("postgresql");
    dumper.dump(file);
    dumper.restore(file);

    assertThat(runner.commands.getFirst())
        .startsWith("pg_dump", "--format=custom", "--no-owner", "--no-privileges")
        .contains("--file=" + file.toAbsolutePath(), "--username=repsy", "--no-password")
        .noneMatch(argument -> argument.contains("secret-pw"));
    assertThat(runner.commands.get(1))
        .startsWith("pg_restore")
        .contains("--exit-on-error", "--single-transaction")
        .endsWith(file.toAbsolutePath().toString());
    assertThat(runner.environments).allSatisfy(env -> assertThat(env).containsKey("PGPASSWORD"));
    assertThat(runner.workDirs).containsOnly(this.dir.toAbsolutePath());
  }

  private static final class RecordingRunner extends PostgresClientRunner {

    private final List<List<String>> commands = new ArrayList<>();
    private final List<Map<String, String>> environments = new ArrayList<>();
    private final List<Path> workDirs = new ArrayList<>();

    @Override
    public void run(
        final List<String> command,
        final Map<String, String> environment,
        final Duration timeout,
        final Path workDir) {
      this.commands.add(List.copyOf(command));
      this.environments.add(Map.copyOf(environment));
      this.workDirs.add(workDir);
    }
  }
}
