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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Backup work directory (RPS-2971)")
class BackupWorkDirUtilsTest {

  @Test
  @DisplayName("is readable by its owner only and deleted with its files")
  void ownerOnlyAndDeleted() throws IOException {
    final var dir = BackupWorkDirUtils.create();
    Files.writeString(Files.createDirectories(dir.resolve("sub")).resolve("dump"), "plain");

    if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
      assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)))
          .isEqualTo("rwx------");
    }

    BackupWorkDirUtils.delete(dir);
    assertThat(dir).doesNotExist();

    BackupWorkDirUtils.delete(dir);
    assertThat(dir).doesNotExist();
  }
}
