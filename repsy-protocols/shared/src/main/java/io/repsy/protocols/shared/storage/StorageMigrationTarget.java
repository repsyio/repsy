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
package io.repsy.protocols.shared.storage;

/**
 * A storage backend an installation's objects can be migrated to (RPS-2970), provided by a storage
 * plugin while the installation still runs on its current backend. Repsy OS migrates to the target
 * named by {@code repsy.storage.migration.target} (env {@code STORAGE_MIGRATION_TARGET}): it wraps
 * every strategy of {@link #registry()} in its encryption decorator and copies the objects of every
 * repository through it, while the installation goes on serving from its current backend. The
 * switch to the target is a configuration change ({@code STORAGE_BACKEND} set to {@link
 * #backend()}) and a restart.
 *
 * <p>The target must lay the objects out as the plugin's {@code StorageStrategyRegistry} for that
 * backend does, so the installation finds them after the switch. It is never asked to store
 * plaintext.
 */
public interface StorageMigrationTarget {

  /**
   * The value of {@code STORAGE_BACKEND} that serves the migrated objects, e.g. {@code
   * repsy-cloud}.
   */
  String backend();

  /** The strategies of the target, one per repository type, without the encryption. */
  StorageStrategyRegistry registry();
}
