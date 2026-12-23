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
package io.repsy.os.shared.storage.controllers;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.core.web.http.NoStore;
import io.repsy.core.web.http.ResponseEntities;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.RepoStorageKeyInfo;
import io.repsy.os.generated.model.StorageEncryptionDiagnosticsInfo;
import io.repsy.os.generated.model.StorageEncryptionInfo;
import io.repsy.os.generated.model.StorageMigrationInfo;
import io.repsy.os.generated.model.StorageRecoveryConfirmForm;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import io.repsy.os.shared.storage.services.RepoStorageRekeyService;
import io.repsy.os.shared.storage.services.StorageEncryptionDiagnosticsService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.os.shared.storage.services.StorageMigrationService;
import io.repsy.os.shared.utils.MultiPortNames;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The key page of the storage encryption (RPS-2951): the state of the master key, its first setup
 * in the panel (generate, download the recovery file, confirm it) and the diagnostics; its
 * rotation, and the storage key and rekey of a repository (RPS-2952); the migration of the
 * installation to encrypted storage (RPS-2970). An ADMIN with a login only: a personal access token
 * is refused with 403 whatever its scopes, as is a USER.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
public class StorageEncryptionController {

  private static final String ROOT = "/api/storage-encryption";
  private static final String REPO_KEY = "/api/repos/{repoName}/storage-key";
  private static final String MIGRATION = "/api/storage-migration";

  private final PanelAuthHelper panelAuth;
  private final StorageMasterKeyService storageMasterKeyService;
  private final StorageEncryptionDiagnosticsService diagnosticsService;
  private final RepoStorageKeyService repoStorageKeyService;
  private final RepoStorageRekeyService repoStorageRekeyService;
  private final StorageMigrationService storageMigrationService;

  @GetMapping(ROOT)
  public StorageEncryptionInfo getStorageEncryption(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.getInfo();
  }

  @PostMapping(ROOT + "/actions/generate-key")
  public StorageEncryptionInfo generateStorageMasterKey(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.generateKey();
  }

  /** The recovery file: it holds the master key, so it is never cached. */
  @GetMapping(ROOT + "/recovery-file")
  public ResponseEntity<byte[]> downloadStorageRecoveryFile(
      @RequestHeader(AUTHORIZATION) final String authHeader, final HttpServletResponse response) {

    this.panelAuth.authenticateAdminLogin(authHeader);
    NoStore.apply(response);

    final var keyId = this.storageMasterKeyService.recoveryKeyId();
    final var content = this.storageMasterKeyService.exportRecoveryFile();

    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_PLAIN)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename("repsy-storage-recovery-%s.txt".formatted(keyId))
                .build()
                .toString())
        .body(content.getBytes(StandardCharsets.UTF_8));
  }

  @PostMapping(ROOT + "/actions/confirm-recovery")
  public StorageEncryptionInfo confirmStorageRecovery(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @Valid @RequestBody final StorageRecoveryConfirmForm form) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.confirmRecovery(form.getChecksum());
  }

  @GetMapping(ROOT + "/diagnostics")
  public StorageEncryptionDiagnosticsInfo getStorageEncryptionDiagnostics(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.diagnosticsService.getDiagnostics();
  }

  @PostMapping(ROOT + "/actions/start-rotation")
  public StorageEncryptionInfo startStorageKeyRotation(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.startRotation();
  }

  @PostMapping(ROOT + "/actions/confirm-rotation")
  public StorageEncryptionInfo confirmStorageKeyRotation(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @Valid @RequestBody final StorageRecoveryConfirmForm form) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.confirmRotation(form.getChecksum());
  }

  @PostMapping(ROOT + "/actions/cancel-rotation")
  public StorageEncryptionInfo cancelStorageKeyRotation(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMasterKeyService.cancelRotation();
  }

  @GetMapping(REPO_KEY)
  public RepoStorageKeyInfo getRepoStorageKey(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final String repoName) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.repoStorageKeyService.getInfo(repoName);
  }

  @PostMapping(REPO_KEY + "/actions/rekey")
  public ResponseEntity<Void> rekeyRepoStorage(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final String repoName) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    final var info = this.repoStorageRekeyService.startRekey(repoName);

    return ResponseEntities.accepted(
        URI.create("/api/repos/" + info.getRepoName() + "/storage-key"));
  }

  @GetMapping(MIGRATION)
  public StorageMigrationInfo getStorageMigration(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMigrationService.getInfo();
  }

  @PostMapping(MIGRATION + "/actions/start")
  public ResponseEntity<Void> startStorageMigration(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);
    this.storageMigrationService.start();

    return ResponseEntities.accepted(URI.create(MIGRATION));
  }

  @PostMapping(MIGRATION + "/actions/stop")
  public StorageMigrationInfo stopStorageMigration(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.storageMigrationService.stop();
  }
}
