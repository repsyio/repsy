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
package io.repsy.libs.storage.core.contracts;

import io.repsy.libs.storage.core.dtos.BackupObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Where the database backups of an installation are kept (RPS-2971, epic RPS-2948): a flat set of
 * named objects under a {@code backups/} prefix, apart from the artifacts. Repsy OS writes, lists,
 * reads and deletes whole objects only; it encrypts every object before it hands it over, so a
 * store only ever holds ciphertext.
 *
 * <p>Repsy OS ships a file system and an S3 store. A storage plugin may contribute its own bean of
 * this type, which then replaces them: the {@code repsy-cloud} backend keeps the backups in the
 * prefix of the account in Repsy Cloud, with the short-lived key it holds for the artifacts.
 */
public interface BackupStore {

  /** Where the store keeps the backups, for the log: never a secret. */
  String describe();

  /**
   * Stores {@code file} as {@code name}, replacing an object of that name.
   *
   * @throws IOException when the object cannot be stored
   */
  void write(String name, Path file) throws IOException;

  /**
   * The objects of the store, in no particular order.
   *
   * @throws IOException when the store cannot be listed
   */
  List<BackupObject> list() throws IOException;

  /**
   * The content of {@code name}; the caller closes it.
   *
   * @throws IOException when the object is missing or cannot be read
   */
  InputStream read(String name) throws IOException;

  /**
   * Deletes {@code name} for good; a missing object is no error.
   *
   * @throws IOException when the object cannot be deleted
   */
  void delete(String name) throws IOException;
}
