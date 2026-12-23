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
package io.repsy.os.shared.backup.utils;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import lombok.extern.slf4j.Slf4j;

/**
 * The work directory of a backup or a restore (RPS-2971): the plaintext dump lives there between
 * the database and the encryption, so the directory is readable by its owner only, and deleted with
 * everything in it once the backup is stored.
 */
@Slf4j
public final class BackupWorkDirUtils {

  private BackupWorkDirUtils() {}

  /** A new owner-only directory in the default temporary-file directory. */
  public static Path create() throws IOException {
    return Files.createTempDirectory("repsy-backup-", ownerOnly());
  }

  /** Deletes {@code directory} and its files; a failure is logged, never thrown. */
  public static void delete(final Path directory) {
    try (var paths = Files.walk(directory)) {
      paths.sorted(Comparator.reverseOrder()).forEach(BackupWorkDirUtils::deleteQuietly);
    } catch (final IOException e) {
      log.warn("The backup work directory {} cannot be deleted: {}", directory, e.getMessage());
    }
  }

  private static void deleteQuietly(final Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (final IOException e) {
      log.warn("{} cannot be deleted: {}", path, e.getMessage());
    }
  }

  /**
   * Owner-only permissions (SonarCloud S5443): the default temporary directory is shared. On a file
   * system without POSIX attributes the default attributes apply.
   */
  private static FileAttribute<?>[] ownerOnly() {
    return FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
        ? new FileAttribute<?>[] {
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        }
        : new FileAttribute<?>[0];
  }
}
