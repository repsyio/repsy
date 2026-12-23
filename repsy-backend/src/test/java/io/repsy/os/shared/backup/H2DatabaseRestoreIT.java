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

import io.repsy.os.shared.backup.dumpers.H2DatabaseDumper;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;

/**
 * The backup and restore of RPS-2971 on the embedded H2 database ({@code SCRIPT} and {@code
 * RUNSCRIPT}), each installation with a database file of its own, in the URL form of the image.
 */
// RPS-2730: embedded H2 dialect check of what PostgresDatabaseRestoreIT covers; see "Testing" in
// AGENTS.md.
@Tag("extended")
@DisplayName("Database backup and restore on the embedded H2 database, through S3 (RPS-2971)")
class H2DatabaseRestoreIT extends AbstractDatabaseRestoreIT {

  @TempDir private Path databases;

  @Override
  protected Map<String, String> sourceDatabase() {
    return this.database("lost");
  }

  @Override
  protected Map<String, String> targetDatabase() {
    return this.database("new");
  }

  @Override
  protected String dialect() {
    return H2DatabaseDumper.DUMP_DIALECT;
  }

  private Map<String, String> database(final String name) {
    return Map.of(
        "spring.datasource.url",
        "jdbc:h2:file:%s;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
            .formatted(this.databases.resolve(name).resolve("repsy")),
        "spring.datasource.username",
        "sa",
        "spring.datasource.password",
        "");
  }
}
