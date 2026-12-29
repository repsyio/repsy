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
package io.repsy.os.server.protocols.shared.proxy.services;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.RelativePath;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.exceptions.IsADirectoryException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.generated.model.CacheStatsInfo;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.shared.constants.ProxyCacheConstants;
import io.repsy.protocols.shared.storage.EncryptedTempFile;
import io.repsy.protocols.shared.storage.SpoolingInputStream;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * The files a proxy repository keeps from its upstreams (RPS-2977). They are stored in the storage
 * of the repository, below a directory no client can address, so the storage backend, the
 * encryption, its key rotation, the storage migration and the delete of the repository cover them
 * without knowing them. They are no part of the disk usage of the repository.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProxyCacheService {

  private final StorageStrategyRegistry storageStrategyRegistry;
  private final AuditEventService auditEventService;

  @Qualifier(MaintenanceTaskExecutorConfig.BEAN_NAME)
  private final Executor maintenanceTaskExecutor;

  @SneakyThrows
  public Optional<Resource> find(final RepoInfo repoInfo, final String path) {
    try {
      return this.storage(repoInfo)
          .get(cachePath(repoInfo.getStorageKey(), path), repoInfo.getName());
    } catch (final IsADirectoryException _) {
      return Optional.empty();
    }
  }

  /** Whether the cached file was stored longer than {@code ttl} ago. */
  public boolean isOlderThan(final RepoInfo repoInfo, final String path, final Duration ttl) {

    final var slash = path.lastIndexOf('/');
    final var directory = cachePath(repoInfo.getStorageKey(), path.substring(0, slash + 1));
    final var name = path.substring(slash + 1);

    return this.storage(repoInfo).listStaleFiles(directory, Instant.now().minus(ttl)).stream()
        .anyMatch(file -> file.name().equals(name));
  }

  public void store(final RepoInfo repoInfo, final String path, final InputStream content) {
    this.storage(repoInfo)
        .write(repoInfo.getName(), cachePath(repoInfo.getStorageKey(), path), content);
  }

  /**
   * The same content, copied to the cache in the background once it was read to its end without a
   * failure. Content that cannot be copied is still served, only not cached.
   */
  public InputStream storeWhileRead(
      final RepoInfo repoInfo, final String path, final InputStream content) {

    try {
      return new SpoolingInputStream(
          content,
          file ->
              this.maintenanceTaskExecutor.execute(() -> this.storeSpooled(repoInfo, path, file)));
    } catch (final IOException e) {
      log.warn("{} is not cached, its temporary file failed: {}", path, e.getMessage());
      return content;
    }
  }

  private void storeSpooled(
      final RepoInfo repoInfo, final String path, final EncryptedTempFile file) {

    try (file) {
      this.store(repoInfo, path, file.openInputStream());
    } catch (final IOException | RuntimeException e) {
      log.warn("Could not cache {} of {}", path, repoInfo.getName(), e);
    }
  }

  /**
   * Empties the cache in the background, as a large one takes a while. It can be fetched again, so
   * it is erased and does not go to the trash.
   */
  public void clear(final RepoInfo repoInfo) {

    requireEnabled(repoInfo);

    this.auditEventService.record(
        AuditActions.PROXY_CACHE_CLEAR, AuditTarget.repo(repoInfo.getId(), repoInfo.getName()));
    this.maintenanceTaskExecutor.execute(() -> this.erase(repoInfo));
  }

  private void erase(final RepoInfo repoInfo) {

    final var storage = this.storage(repoInfo);
    final var root = cachePath(repoInfo.getStorageKey(), "");

    try {
      if (storage.canMoveAndErase()) {
        storage.erase(root);
      } else {
        storage.delete(root);
      }
    } catch (final RuntimeException e) {
      log.error("Could not clear the proxy cache of {}", repoInfo.getName(), e);
    }
  }

  public CacheStatsInfo getStats(final RepoInfo repoInfo) {

    requireEnabled(repoInfo);

    if (this.list(repoInfo, new RelativePath("")).isEmpty()) {
      return CacheStatsInfo.builder().totalSize(0L).filesCount(0L).build();
    }

    final var files =
        this.storage(repoInfo).listStorageItems(cachePath(repoInfo.getStorageKey(), "")).stream()
            .filter(item -> !item.isDirectory())
            .toList();

    return CacheStatsInfo.builder()
        .totalSize(files.stream().mapToLong(StorageItemInfo::getSize).sum())
        .filesCount((long) files.size())
        .build();
  }

  /** One folder of the cache; a folder that does not exist (any more) is empty. */
  public List<StorageItemInfo> list(final RepoInfo repoInfo, final RelativePath path) {

    requireEnabled(repoInfo);

    try {
      return this.storage(repoInfo)
          .listDirectoryContents(cachePath(repoInfo.getStorageKey(), path.getPath()));
    } catch (final ItemNotFoundException _) {
      return List.of();
    }
  }

  private static void requireEnabled(final RepoInfo repoInfo) {
    if (!repoInfo.isCacheEnabled()) {
      throw new ItemNotFoundException(ErrorConstants.CACHE_NOT_ENABLED);
    }
  }

  private StorageStrategy storage(final RepoInfo repoInfo) {
    return this.storageStrategyRegistry.get(repoInfo.getType());
  }

  private static StoragePath cachePath(final UUID storageKey, final String path) {

    final var relative = path.startsWith("/") ? path.substring(1) : path;
    final var directory = ProxyCacheConstants.DIRECTORY;

    return StoragePath.of(storageKey, relative.isEmpty() ? directory : directory + "/" + relative);
  }
}
