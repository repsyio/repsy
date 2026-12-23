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
package io.repsy.os.shared.backup.stores;

import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.libs.storage.core.dtos.BackupObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the backups in a directory ({@code REPSY_BACKUP_DIRECTORY}, RPS-2971). It survives a
 * damaged database, not the loss of the machine, unless the directory is a mount of another one: an
 * installation that must survive that uses S3 or the {@code repsy-cloud} backend.
 */
public class FileSystemBackupStore implements BackupStore {

  private final Path directory;

  public FileSystemBackupStore(final Path directory) {
    this.directory = directory.toAbsolutePath().normalize();
  }

  @Override
  public String describe() {
    return "directory " + this.directory;
  }

  @Override
  public void write(final String name, final Path file) throws IOException {
    Files.createDirectories(this.directory);
    final var target = this.resolve(name);
    final var partial = this.directory.resolve(name + ".partial");
    Files.copy(file, partial, StandardCopyOption.REPLACE_EXISTING);
    Files.move(
        partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  @Override
  public List<BackupObject> list() throws IOException {
    if (!Files.isDirectory(this.directory)) {
      return List.of();
    }

    final var objects = new ArrayList<BackupObject>();

    try (var files = Files.list(this.directory)) {
      for (final var file : files.filter(Files::isRegularFile).toList()) {
        objects.add(
            new BackupObject(
                file.getFileName().toString(),
                Files.size(file),
                Files.getLastModifiedTime(file).toInstant()));
      }
    }

    return objects;
  }

  @Override
  public InputStream read(final String name) throws IOException {
    return Files.newInputStream(this.resolve(name));
  }

  @Override
  public void delete(final String name) throws IOException {
    Files.deleteIfExists(this.resolve(name));
  }

  private Path resolve(final String name) throws IOException {
    final var path = this.directory.resolve(name).normalize();

    if (!this.directory.equals(path.getParent())) {
      throw new IOException("Not a backup name: " + name);
    }

    return path;
  }
}
