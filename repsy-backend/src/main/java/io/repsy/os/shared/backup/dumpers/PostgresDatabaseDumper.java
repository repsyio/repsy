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

import com.google.common.base.Splitter;
import io.repsy.os.shared.backup.configs.BackupProperties;
import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Dumps PostgreSQL with {@code pg_dump} in its custom format and loads it with {@code pg_restore}
 * (RPS-2971). The client tools come with the image; they must be of the server's major version or
 * newer. {@code pg_dump} reads one snapshot, so the dump is consistent while the application
 * writes. The restore runs in one transaction and stops at the first error.
 */
public class PostgresDatabaseDumper implements DatabaseDumper {

  public static final String DUMP_DIALECT = "postgresql";

  private static final String JDBC_PREFIX = "jdbc:";
  private static final int DEFAULT_PORT = 5432;

  private final Connection connection;
  private final BackupProperties.Postgres tools;
  private final PostgresClientRunner runner;

  public PostgresDatabaseDumper(
      final Connection connection,
      final BackupProperties.Postgres tools,
      final PostgresClientRunner runner) {
    this.connection = connection;
    this.tools = tools;
    this.runner = runner;
  }

  @Override
  public String dialect() {
    return DUMP_DIALECT;
  }

  @Override
  public void dump(final Path target) throws IOException {
    final var command = new ArrayList<String>();
    command.add(this.tools.pgDump());
    command.add("--format=custom");
    command.add("--no-owner");
    command.add("--no-privileges");
    command.add("--file=" + target.toAbsolutePath());
    command.addAll(this.connection.arguments());
    this.run(command, target);
  }

  @Override
  public void restore(final Path source) throws IOException {
    final var command = new ArrayList<String>();
    command.add(this.tools.pgRestore());
    command.add("--no-owner");
    command.add("--no-privileges");
    command.add("--exit-on-error");
    command.add("--single-transaction");
    command.addAll(this.connection.arguments());
    command.add(source.toAbsolutePath().toString());
    this.run(command, source);
  }

  private void run(final List<String> command, final Path file) throws IOException {
    final var workDir = Objects.requireNonNull(file.toAbsolutePath().getParent());
    this.runner.run(command, this.connection.environment(), this.tools.timeout(), workDir);
  }

  /** Where the database is, from the JDBC URL of the application. */
  public record Connection(
      String host,
      int port,
      String database,
      @Nullable String username,
      @Nullable String password,
      @Nullable String sslMode) {

    /**
     * The connection of a JDBC URL with one host.
     *
     * @throws IllegalArgumentException when {@code jdbcUrl} is no such PostgreSQL URL
     */
    public static Connection parse(
        final String jdbcUrl, final @Nullable String username, final @Nullable String password) {
      if (!jdbcUrl.startsWith(JDBC_PREFIX + DUMP_DIALECT + "://")) {
        throw new IllegalArgumentException("Not a PostgreSQL JDBC URL with a host");
      }

      final var uri = URI.create(jdbcUrl.substring(JDBC_PREFIX.length()));
      final var host = uri.getHost();
      final var path = uri.getPath();

      if (host == null || path == null || path.length() < 2) {
        throw new IllegalArgumentException(
            "The database backup needs a PostgreSQL JDBC URL with one host and a database name");
      }

      final int port = uri.getPort() < 0 ? DEFAULT_PORT : uri.getPort();
      return new Connection(
          host, port, path.substring(1), username, password, queryValue(uri, "sslmode"));
    }

    List<String> arguments() {
      final var arguments = new ArrayList<String>();
      arguments.add("--host=" + this.host);
      arguments.add("--port=" + this.port);

      if (this.username != null) {
        arguments.add("--username=" + this.username);
      }

      arguments.add("--dbname=" + this.database);
      arguments.add("--no-password");
      return arguments;
    }

    Map<String, String> environment() {
      final var environment = new HashMap<String, String>();

      if (this.password != null) {
        environment.put("PGPASSWORD", this.password);
      }

      if (this.sslMode != null) {
        environment.put("PGSSLMODE", this.sslMode);
      }

      return environment;
    }

    private static @Nullable String queryValue(final URI uri, final String name) {
      final var query = uri.getQuery();

      if (query == null) {
        return null;
      }

      for (final var pair : Splitter.on('&').split(query)) {
        final var separator = pair.indexOf('=');

        if (separator > 0 && pair.substring(0, separator).equals(name)) {
          return pair.substring(separator + 1);
        }
      }

      return null;
    }

    @Override
    public String toString() {
      return "Connection[%s:%d/%s as %s]"
          .formatted(this.host, this.port, this.database, this.username);
    }
  }
}
