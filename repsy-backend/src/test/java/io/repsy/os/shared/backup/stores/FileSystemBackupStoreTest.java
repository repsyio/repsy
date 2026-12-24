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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import io.repsy.libs.storage.core.dtos.BackupObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("File system backup store (RPS-2971)")
class FileSystemBackupStoreTest {

  @TempDir private Path dir;

  @Test
  @DisplayName("writes, lists, reads and deletes backups in its directory")
  void storesBackups() throws IOException {
    final var store = new FileSystemBackupStore(this.dir.resolve("backups"));
    assertThat(store.list()).isEmpty();

    store.write("a.rbk", Files.writeString(this.dir.resolve("file"), "cipher"));

    assertThat(store.describe()).contains("backups");
    assertThat(store.list())
        .extracting(BackupObject::name, BackupObject::size)
        .containsExactly(tuple("a.rbk", 6L));
    try (var in = store.read("a.rbk")) {
      assertThat(in.readAllBytes()).asString().isEqualTo("cipher");
    }

    store.delete("a.rbk");
    store.delete("a.rbk");
    assertThat(store.list()).isEmpty();
  }

  @Test
  @DisplayName("refuses a name outside its directory")
  void refusesTraversal() {
    final var store = new FileSystemBackupStore(this.dir.resolve("backups"));

    assertThatThrownBy(() -> store.read("../secret")).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> store.delete("sub/a.rbk")).isInstanceOf(IOException.class);
  }
}
