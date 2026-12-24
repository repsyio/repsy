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

import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Dumps the embedded H2 database with {@code SCRIPT} and loads it with {@code RUNSCRIPT}
 * (RPS-2971).
 *
 * <p>Not {@code BACKUP TO}: that copies the database file, which only the H2 version that wrote it
 * reads, and which can only be put back while the database is closed. The restore runs in the
 * starting application, whose connection pool already has the new, empty database open, and a
 * backup should outlive an upgrade of H2. {@code SCRIPT} writes SQL from one consistent snapshot
 * and {@code RUNSCRIPT} replays it into the open database.
 */
public class H2DatabaseDumper implements DatabaseDumper {

  public static final String DUMP_DIALECT = "h2";

  private final DataSource dataSource;

  public H2DatabaseDumper(final DataSource dataSource) {
    this.dataSource = dataSource;
  }

  @Override
  public String dialect() {
    return DUMP_DIALECT;
  }

  @Override
  public void dump(final Path target) throws IOException {
    this.execute("SCRIPT TO ? COMPRESSION GZIP", target);
  }

  @Override
  public void restore(final Path source) throws IOException {
    this.execute("RUNSCRIPT FROM ? COMPRESSION GZIP", source);
  }

  private void execute(final String sql, final Path file) throws IOException {
    try (var connection = this.dataSource.getConnection();
        var statement = connection.prepareStatement(sql)) {
      statement.setString(1, file.toAbsolutePath().toString());
      statement.execute();
    } catch (final SQLException e) {
      throw new IOException("H2: " + e.getMessage(), e);
    }
  }
}
