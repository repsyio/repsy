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
package io.repsy.libs.storage.core.services;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.springframework.core.io.Resource;

public interface StorageStrategy {

  void createDirectory(String name) throws IsADirectoryException;

  /**
   * Soft-deletes the file or directory at {@code storagePath}: it is moved out of the way, not
   * erased, so it is recoverable until {@link #clearTrash()} permanently removes it after the
   * configured retention period elapses. There is no separate hard-delete operation; a caller that
   * needs the space back immediately still has to wait out the retention period.
   *
   * <p>Idempotent: an object that does not exist (any more) counts as deleted and the call returns
   * without doing anything. An object that exists but cannot be removed still fails.
   */
  void delete(StoragePath storagePath);

  /**
   * Permanently removes the trashed files and directories whose retention period has elapsed. Does
   * not touch anything moved into the trash more recently than that. Idempotent: an item already
   * removed by an earlier or concurrent pass is simply not counted again.
   *
   * @return a future that completes with what the pass actually removed, or completes exceptionally
   *     if the pass failed partway through
   */
  CompletableFuture<TrashCleanupResult> clearTrash();

  /**
   * Whether this strategy implements {@link #move} and {@link #erase} (RPS-2979). A strategy that
   * wraps another one and keeps a trash of its own (the encrypted storage) needs both; a strategy
   * that predates them answers false, and the wrapper falls back to {@link #delete}.
   */
  default boolean canMoveAndErase() {
    return false;
  }

  /**
   * Moves the object at {@code source}, or every object below the directory {@code source}, to
   * {@code target}, keeping the paths below it. An object already at the target is replaced, and a
   * directory already at the target receives the objects next to the ones it has. Nothing goes to
   * the trash. Idempotent: a source that holds nothing (any more) moves nothing.
   *
   * @throws UnsupportedOperationException when {@link #canMoveAndErase} answers false
   */
  default void move(final StoragePath source, final StoragePath target) {
    throw new UnsupportedOperationException(
        "%s cannot move %s to %s"
            .formatted(this.getClass().getName(), source.getPath(), target.getPath()));
  }

  /**
   * Removes the object at {@code path}, or the directory {@code path} with everything below it, for
   * good: unlike {@link #delete}, it does not go to the trash. Idempotent: a path that holds
   * nothing removes nothing.
   *
   * @return what was removed
   * @throws UnsupportedOperationException when {@link #canMoveAndErase} answers false
   */
  default TrashCleanupResult erase(final StoragePath path) {
    throw new UnsupportedOperationException(
        "%s cannot erase %s".formatted(this.getClass().getName(), path.getPath()));
  }

  long calculatePathUsage(StoragePath paths);

  long getFileUsage(StoragePath storagePath, String repoName) throws IOException;

  /**
   * Renames the object to {@code digest}. Answers the disk usage the rename changed: zero when the
   * object was moved, and minus its size when the digest already existed and the object was dropped
   * as a redundant copy.
   */
  BaseUsages renameObject(StoragePath storagePath, String digest);

  BaseUsages write(String repoName, StoragePath storagePath, InputStream inputStream);

  BaseUsages append(String repoName, StoragePath path, byte[] data);

  /**
   * Appends the bytes of {@code inputStream} to the object, creating it when it does not exist yet.
   * The stream is copied as it is read, so a chunk of any size is appended without being held in
   * memory. Answers the appended bytes as the disk usage change, so the usage of a chunked upload
   * adds up to the size of the object. A copy that fails halfway leaves the object as it was before
   * the call, so a client can send the chunk again.
   */
  BaseUsages appendStream(String repoName, StoragePath storagePath, InputStream inputStream);

  /**
   * Lists the regular files directly under {@code directory} whose last modification is before
   * {@code notModifiedSince}. Subdirectories are skipped, and a directory that does not exist has
   * no stale files.
   */
  List<StaleFile> listStaleFiles(StoragePath directory, Instant notModifiedSince);

  Optional<Resource> get(StoragePath path, String repoName) throws IsADirectoryException;

  /** List all items in the storage path. (not including subdirectories) */
  List<StorageItemInfo> listDirectoryContents(StoragePath storagePath);

  /**
   * List all items in the storage path including subdirectories if repoId is not null, this method
   * lists all items in the repository, including items in all subdirectories. If repoId is null,
   * only lists items in the storage path.
   */
  List<StorageItemInfo> listStorageItems(StoragePath storagePath);

  BaseUsages getUsages(StoragePath storagePath, String repoName, long contentLength)
      throws IOException;
}
