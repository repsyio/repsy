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

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.entities.StorageMasterKey;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository.MasterKeyUsage;
import io.repsy.os.shared.storage.repositories.StorageMasterKeyRepository;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The persistence of the storage master key record (RPS-2951) and its audit events, each in the
 * transaction that makes the change.
 */
@Service
@RequiredArgsConstructor
public class StorageMasterKeyTxService {

  private final StorageMasterKeyRepository storageMasterKeyRepository;
  private final RepoStorageKeyRepository repoStorageKeyRepository;
  private final AuditEventService auditEventService;

  @Transactional(readOnly = true)
  public Optional<StorageMasterKey> findCurrentKey() {
    return this.storageMasterKeyRepository.findFirstByRetiredAtIsNullOrderByCreatedAtDescIdDesc();
  }

  /** The newest data key of any repository, the one the startup check unwraps. */
  @Transactional(readOnly = true)
  public Optional<RepoStorageKey> findNewestRepoKey() {
    return this.repoStorageKeyRepository.findFirstByOrderByCreatedAtDescIdDesc();
  }

  @Transactional(readOnly = true)
  public List<MasterKeyUsage> countReposByMasterKeyId() {
    return this.repoStorageKeyRepository.countReposByMasterKeyId();
  }

  /**
   * Records the master key found in the environment at the first start with the encryption on, as
   * set up and its recovery confirmed: the operator holds the key already. The actor is {@code
   * system}.
   */
  @Transactional
  public StorageMasterKey createEnvironmentKey(final String keyId, final String checkValue) {
    final var saved =
        this.save(keyId, checkValue, StorageMasterKey.SOURCE_ENVIRONMENT, Instant.now());

    this.auditEventService.recordAs(
        AuditActor.system(), AuditActions.STORAGE_KEY_CREATE, target(keyId), details(saved));

    return saved;
  }

  /** Records a master key the caller generated in the panel, its recovery not yet confirmed. */
  @Transactional
  public StorageMasterKey createPanelKey(final String keyId, final String checkValue) {
    final var saved = this.save(keyId, checkValue, StorageMasterKey.SOURCE_PANEL, null);

    this.auditEventService.record(AuditActions.STORAGE_KEY_CREATE, target(keyId), details(saved));

    return saved;
  }

  @Transactional
  public StorageMasterKey confirmRecovery(final UUID id) {
    final var key = this.storageMasterKeyRepository.findById(id).orElseThrow();
    key.setRecoveryConfirmedAt(Instant.now());

    final var saved = this.storageMasterKeyRepository.saveAndFlush(key);
    this.auditEventService.record(
        AuditActions.STORAGE_KEY_RECOVERY_CONFIRM, target(saved.getKeyId()));

    return saved;
  }

  @Transactional
  public void recordRecoveryExport(final String keyId) {
    this.auditEventService.record(AuditActions.STORAGE_KEY_RECOVERY_EXPORT, target(keyId));
  }

  /** Marks the data keys of RPS-2950 as wrapped by {@code keyId}; the caller unwrapped one. */
  @Transactional
  public int markUnmarkedRepoKeys(final String keyId) {
    return this.repoStorageKeyRepository.updateUnmarkedMasterKeyId(keyId);
  }

  private StorageMasterKey save(
      final String keyId,
      final String checkValue,
      final String source,
      final @Nullable Instant confirmedAt) {
    final var key = new StorageMasterKey();
    key.setKeyId(keyId);
    key.setCheckValue(checkValue);
    key.setSource(source);
    key.setRecoveryConfirmedAt(confirmedAt);

    return this.storageMasterKeyRepository.saveAndFlush(key);
  }

  private static AuditTarget target(final String keyId) {
    return AuditTarget.of(AuditTargetTypes.STORAGE_MASTER_KEY, keyId);
  }

  private static Map<String, Object> details(final StorageMasterKey key) {
    return Map.of(AuditDetailKeys.METHOD, key.getSource().toLowerCase(Locale.ROOT));
  }
}
