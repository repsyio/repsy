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
package io.repsy.os.shared.storage.services;

import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.generated.model.StorageEncryptionDiagnosticsInfo;
import io.repsy.os.generated.model.StorageMasterKeyUsageItem;
import io.repsy.os.generated.model.StorageObjectSampleInfo;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.UncheckedIOException;
import java.util.NoSuchElementException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * The diagnostics of the key page (RPS-2951): the master key id, how many repositories have a data
 * key under each master key id, and the header of one stored object, read without decrypting it.
 * Nothing here holds a key.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StorageEncryptionDiagnosticsService {

  /** The most directory listings the sample object is looked for in. */
  static final int SAMPLE_MAX_LISTINGS = 50;

  private final StorageMasterKeyService storageMasterKeyService;
  private final StorageMasterKeyTxService storageMasterKeyTxService;
  private final RepoTxService repoTxService;
  private final StorageStrategyRegistry storageStrategyRegistry;

  public StorageEncryptionDiagnosticsInfo getDiagnostics() {
    final var info = new StorageEncryptionDiagnosticsInfo();
    info.setKeyId(this.storageMasterKeyService.getInfo().getKeyId());
    info.setMasterKeys(
        this.storageMasterKeyTxService.countReposByMasterKeyId().stream()
            .map(
                usage ->
                    new StorageMasterKeyUsageItem()
                        .keyId(usage.getMasterKeyId())
                        .repoCount(usage.getRepoCount()))
            .toList());

    if (this.storageMasterKeyService.isEnabled()) {
      this.addSample(info);
    }

    return info;
  }

  private void addSample(final StorageEncryptionDiagnosticsInfo info) {
    final var repo =
        this.storageMasterKeyTxService
            .findNewestRepoKey()
            .filter(key -> this.repoTxService.repoExists(key.getRepoId()))
            .map(key -> this.repoTxService.requireRepo(key.getRepoId()));

    if (repo.isEmpty() || repo.get().getType() == null) {
      return;
    }

    try {
      this.sampleHeader(repo.get())
          .ifPresent(
              header ->
                  info.setSample(
                      new StorageObjectSampleInfo()
                          .repoName(repo.get().getName())
                          .formatVersion(ObjectHeader.FORMAT_VERSION)
                          .algorithmId(header.algorithmId())
                          .repoKeyId(header.keyId())));
    } catch (final EncryptedObjectException e) {
      info.setSampleError(e.getMessage());
    } catch (final StorageEncryptionNotReadyException
        | NoSuchElementException
        | UncheckedIOException e) {
      log.warn("No sample object header for {}: {}", repo.get().getName(), e.getMessage());
      info.setSampleError(e.getMessage());
    }
  }

  private Optional<ObjectHeader> sampleHeader(final Repo repo) throws EncryptedObjectException {
    final var type = repo.getType();

    if (type == null
        || !(this.storageStrategyRegistry.get(type) instanceof final EncryptedStorageStrategy s)) {
      return Optional.empty();
    }

    return s.findSampleHeader(repo.getId(), SAMPLE_MAX_LISTINGS);
  }
}
