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
package io.repsy.os.shared.storage.configs;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The migration of the installation to encrypted storage (RPS-2970): {@code
 * repsy.storage.migration.target} (env {@code STORAGE_MIGRATION_TARGET}) names the storage backend
 * the objects are copied to, {@code repsy-cloud}; a storage plugin provides it. Empty, the default,
 * means no migration. While it is set the master key is set up as for the encryption, and the
 * installation serves from its current backend until {@code STORAGE_BACKEND} is switched.
 *
 * @param target the {@code STORAGE_BACKEND} value of the target; blank for no migration
 */
@ConfigurationProperties(prefix = "repsy.storage.migration")
public record StorageMigrationProperties(@Nullable String target) {

  /** Whether a migration target is configured. */
  public boolean hasTarget() {
    return this.target != null && !this.target.isBlank();
  }
}
