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
import io.repsy.os.shared.storage.entities.RepoStorageRekey;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.repositories.RepoStorageRekeyRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The persistence of the repository data keys (RPS-2950), their rekeys and their shredding
 * (RPS-2952), with the audit events, each in the transaction that makes the change.
 */
@Service
@RequiredArgsConstructor
public class RepoStorageKeyTxService {

  private final RepoStorageKeyRepository repoStorageKeyRepository;
  private final RepoStorageRekeyRepository repoStorageRekeyRepository;
  private final AuditEventService auditEventService;

  /**
   * Stores a new wrapped key in a transaction of its own: an object encrypted with it may be stored
   * before the caller's transaction ends, so the key has to survive a rollback of that transaction.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public RepoStorageKey createKey(
      final UUID repoId, final String wrappedKey, final String masterKeyId) {
    return this.repoStorageKeyRepository.saveAndFlush(newKey(repoId, wrappedKey, masterKeyId));
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageKey> findCurrentKey(final UUID repoId) {
    return this.repoStorageKeyRepository.findFirstByRepoIdOrderByCreatedAtDescIdDesc(repoId);
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageKey> findKey(final UUID keyId) {
    return this.repoStorageKeyRepository.findById(keyId);
  }

  /**
   * Starts a rekey (RPS-2952): stores the new key of the repository and the rekey, in one
   * transaction, so a repository never has a second key without the rekey that explains it.
   */
  @Transactional
  public RepoStorageRekey startRekey(
      final RepoStorageKey previous,
      final String repoName,
      final String wrappedKey,
      final String masterKeyId) {
    final var key =
        this.repoStorageKeyRepository.saveAndFlush(
            newKey(previous.getRepoId(), wrappedKey, masterKeyId));
    final var rekey = new RepoStorageRekey();
    rekey.setRepoId(previous.getRepoId());
    rekey.setPreviousKeyId(previous.getId());
    rekey.setNewKeyId(key.getId());
    rekey.setState(RepoStorageRekey.STATE_RUNNING);
    rekey.setStartedAt(Instant.now());

    final var saved = this.repoStorageRekeyRepository.saveAndFlush(rekey);
    this.auditEventService.record(
        AuditActions.STORAGE_KEY_REKEY_START,
        AuditTarget.repo(previous.getRepoId(), repoName),
        Map.of(
            AuditDetailKeys.FROM, previous.getId().toString(),
            AuditDetailKeys.TO, key.getId().toString()));

    return saved;
  }

  @Transactional(readOnly = true)
  public List<RepoStorageRekey> findRunningRekeys() {
    return this.repoStorageRekeyRepository.findAllByStateOrderByStartedAtAscIdAsc(
        RepoStorageRekey.STATE_RUNNING);
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageRekey> findNewestRekey(final UUID repoId) {
    return this.repoStorageRekeyRepository.findFirstByRepoIdOrderByStartedAtDescIdDesc(repoId);
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageRekey> findRekey(final UUID rekeyId) {
    return this.repoStorageRekeyRepository.findById(rekeyId);
  }

  @Transactional
  public void addMovedObjects(final UUID rekeyId, final long count) {
    this.repoStorageRekeyRepository.addMovedObjects(rekeyId, count);
  }

  /**
   * Finishes a rekey: deletes the previous key, whose objects all moved, unless the repository is
   * gone ({@code repoName} null): its keys then wait for the end of its trash window.
   */
  @Transactional
  public RepoStorageRekey finishRekey(final UUID rekeyId, final @Nullable String repoName) {
    final var rekey = this.repoStorageRekeyRepository.findById(rekeyId).orElseThrow();
    final AuditTarget target;

    if (repoName == null) {
      target = AuditTarget.of(AuditTargetTypes.STORAGE_REPO_KEY, rekey.getRepoId().toString());
    } else {
      this.repoStorageKeyRepository.deleteById(rekey.getPreviousKeyId());
      target = AuditTarget.repo(rekey.getRepoId(), repoName);
    }

    rekey.setState(RepoStorageRekey.STATE_DONE);
    rekey.setFinishedAt(Instant.now());

    final var saved = this.repoStorageRekeyRepository.saveAndFlush(rekey);
    this.auditEventService.recordAs(
        AuditActor.system(),
        AuditActions.STORAGE_KEY_REKEY_FINISH,
        target,
        Map.of(AuditDetailKeys.COUNT, saved.getMovedObjects()));

    return saved;
  }

  /**
   * Schedules the shredding of the keys of a deleted repository at {@code shredAfter}, or cancels
   * it with null.
   */
  @Transactional
  public void scheduleShred(final UUID repoId, final @Nullable Instant shredAfter) {
    this.repoStorageKeyRepository.updateShredAfter(repoId, shredAfter);
  }

  /** The repositories whose keys are due to be shredded. */
  @Transactional(readOnly = true)
  public List<UUID> findReposToShred(final Instant now) {
    return this.repoStorageKeyRepository.findAllByShredAfterBefore(now).stream()
        .map(RepoStorageKey::getRepoId)
        .distinct()
        .toList();
  }

  /**
   * Deletes the keys and rekeys of a deleted repository, the crypto-shredding of RPS-2952: what is
   * left of its objects, in the trash or anywhere else, cannot be decrypted any more.
   *
   * @return the ids of the keys deleted
   */
  @Transactional
  public List<UUID> shredKeys(final UUID repoId) {
    final var keys = this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(repoId);

    this.repoStorageKeyRepository.deleteAll(keys);
    this.repoStorageRekeyRepository.deleteAllByRepoId(repoId);
    this.auditEventService.recordAs(
        AuditActor.system(),
        AuditActions.STORAGE_KEY_SHRED,
        AuditTarget.of(AuditTargetTypes.STORAGE_REPO_KEY, repoId.toString()),
        Map.of(AuditDetailKeys.COUNT, keys.size()));

    return keys.stream().map(RepoStorageKey::getId).toList();
  }

  private static RepoStorageKey newKey(
      final UUID repoId, final String wrappedKey, final String masterKeyId) {
    final var key = new RepoStorageKey();
    key.setRepoId(repoId);
    key.setWrappedKey(wrappedKey);
    key.setMasterKeyId(masterKeyId);

    return key;
  }
}
