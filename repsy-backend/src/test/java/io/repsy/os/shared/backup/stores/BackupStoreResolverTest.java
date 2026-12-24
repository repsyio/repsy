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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.os.shared.backup.configs.BackupProperties;
import java.nio.file.Path;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("Backup store resolution (RPS-2971)")
class BackupStoreResolverTest {

  @TempDir private Path dir;

  private static BackupProperties properties(
      final @Nullable Path directory, final @Nullable String bucket) {
    return new BackupProperties(
        true,
        "0 30 2 * * *",
        7,
        Duration.ofMinutes(15),
        null,
        directory,
        new BackupProperties.S3(
            "http://localhost:9000", null, bucket, "backups", "key", "secret", true),
        new BackupProperties.Postgres("pg_dump", "pg_restore", Duration.ofHours(2)));
  }

  @SuppressWarnings("unchecked")
  private static BackupStoreResolver resolver(
      final @Nullable BackupStore plugin, final BackupProperties properties, final String backend) {
    final ObjectProvider<BackupStore> provider = mock(ObjectProvider.class);
    when(provider.getIfUnique()).thenReturn(plugin);
    return new BackupStoreResolver(provider, properties, backend);
  }

  @Test
  @DisplayName("takes the store of a storage plugin first")
  void pluginFirst() {
    final var plugin = mock(BackupStore.class);
    when(plugin.describe()).thenReturn("Repsy Cloud");
    final var resolver = resolver(plugin, properties(this.dir, "bucket"), "repsy-cloud");

    assertThat(resolver.resolve()).isSameAs(plugin).isSameAs(resolver.resolve());
    resolver.destroy();
  }

  @Test
  @DisplayName("then an S3 bucket, then the directory")
  void s3ThenDirectory() {
    final var s3 = resolver(null, properties(this.dir, "repsy-backups"), "file-system");
    assertThat(s3.resolve()).isInstanceOf(S3BackupStore.class);
    assertThat(s3.resolve().describe()).contains("repsy-backups").contains("backups/");
    s3.destroy();
    s3.destroy();

    final var directory = resolver(null, properties(this.dir, null), "file-system");
    assertThat(directory.resolve()).isInstanceOf(FileSystemBackupStore.class);
  }

  @Test
  @DisplayName("has no directory fallback with the repsy-cloud storage, and needs a store")
  void noStore() {
    final var onRepsyCloud = resolver(null, properties(this.dir, null), "repsy-cloud");
    assertThatThrownBy(onRepsyCloud::resolve)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("repsy-cloud");
    final var withoutDirectory = resolver(null, properties(null, null), "file-system");
    assertThatThrownBy(withoutDirectory::resolve)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("REPSY_BACKUP_DIRECTORY");
  }
}
