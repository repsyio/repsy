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
package io.repsy.os.shared.backup.contracts;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Dumps the database of the installation into a file and loads such a file into an empty database
 * (RPS-2971). One implementation per supported database.
 */
public interface DatabaseDumper {

  /** The database the dumps are of: {@code h2} or {@code postgresql}, part of the backup name. */
  String dialect();

  /**
   * Writes a consistent dump of the whole database to {@code target}, while it is in use.
   *
   * @throws IOException when the dump fails
   */
  void dump(Path target) throws IOException;

  /**
   * Loads the dump {@code source} into the database, which must be empty.
   *
   * @throws IOException when the load fails
   */
  void restore(Path source) throws IOException;
}
