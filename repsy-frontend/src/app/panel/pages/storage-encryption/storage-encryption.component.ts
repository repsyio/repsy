///
/// Copyright 2026 the original author or authors.
///
/// Licensed under the Apache License, Version 2.0 (the "License");
/// you may not use this file except in compliance with the License.
/// You may obtain a copy of the License at
///
///      https://www.apache.org/licenses/LICENSE-2.0
///
/// Unless required by applicable law or agreed to in writing, software
/// distributed under the License is distributed on an "AS IS" BASIS,
/// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
/// See the License for the specific language governing permissions and
/// limitations under the License.
///
import { DatePipe } from '@angular/common';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Component, OnDestroy, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom, Observable, Subscription, switchMap, takeWhile, timer } from 'rxjs';

import {
  RepoStorageKeyInfo,
  RepoStorageRekeyState,
  StorageEncryptionApi,
  StorageEncryptionDiagnosticsInfo,
  StorageEncryptionInfo,
  StorageEncryptionState,
  StorageMigrationInfo,
  StorageMigrationPart,
  StorageMigrationPartState,
  StorageMigrationScope,
  StorageMigrationState,
  StorageMigrationUnavailableReason,
} from '../../../../generated/api';
import { ERROR_CODES } from '../../../shared/constants/error-codes';
import { problemCode, problemDetail } from '../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../shared/interceptors/error-handler.interceptor';
import { idFactory } from '../../../shared/utils/unique-id';
import { ToastService } from '../../shared/components/toast/toast.service';
import { ByteFormatter } from '../../shared/utils/byte-formatter';
import { saveBlob } from '../../shared/utils/save-blob.utils';
import { DatabaseBackupComponent } from './database-backup/database-backup.component';

/** How often the page reloads a running migration to encrypted storage. */
export const STORAGE_MIGRATION_POLL_MS = 3000;

const silent = (): { context: HttpContext } => ({ context: new HttpContext().set(SILENT_ERROR, true) });

/** The message of a refused key page action, or null for the problem's own detail. */
export function storageKeyErrorOf(code: string | undefined): string | null {
  switch (code) {
    case ERROR_CODES.STORAGE_RECOVERY_CHECKSUM_MISMATCH:
      return 'The checksum does not match the recovery file of this key. Copy it from the file you saved.';
    case ERROR_CODES.STORAGE_MASTER_KEY_EXISTS:
      return 'A master key is already set up. Reload the page.';
    case ERROR_CODES.STORAGE_ENCRYPTION_SETUP_REQUIRED:
      return 'No master key is set up yet.';
    case ERROR_CODES.STORAGE_MASTER_KEY_FROM_ENVIRONMENT:
      return 'The master key comes from STORAGE_ENCRYPT_KEY: rotate it on the server with STORAGE_ENCRYPT_KEY_PREVIOUS.';
    case ERROR_CODES.STORAGE_KEY_ROTATION_PENDING:
    case ERROR_CODES.STORAGE_KEY_ROTATION_NOT_PENDING:
      return 'The rotation changed meanwhile. Reload the page.';
    case ERROR_CODES.STORAGE_REKEY_RUNNING:
      return 'A rekey of this repository is already running.';
    case ERROR_CODES.STORAGE_REPO_KEY_MISSING:
      return 'This repository has stored nothing yet: it has no key to replace.';
    case ERROR_CODES.STORAGE_MIGRATION_UNAVAILABLE:
      return 'The migration to encrypted storage is not available. Reload the page.';
    case ERROR_CODES.STORAGE_MIGRATION_RUNNING:
      return 'A migration to encrypted storage is already running.';
    case ERROR_CODES.STORAGE_MIGRATION_NOT_RUNNING:
      return 'No migration to encrypted storage is running.';
    default:
      return null;
  }
}

/**
 * The key page of the storage encryption (RPS-2951), for the ADMINs: the state of the master key, its first setup
 * (generate the key, download the recovery file, confirm it with the checksum the file states) and the diagnostics.
 * The master key leaves the server only as the recovery file; the page never shows it.
 *
 * RPS-2952 adds the rotation of a generated master key, in the same steps as its setup, and the rekey of a repository.
 *
 * RPS-2970 adds the migration of an installation that stores its objects as they are to encrypted storage: a
 * background copy into the target storage, polled while it runs. The installation switches to the target only on a
 * restart with STORAGE_BACKEND set to it.
 */
@Component({
  selector: 'app-storage-encryption',
  imports: [DatabaseBackupComponent, DatePipe, FormsModule],
  templateUrl: './storage-encryption.component.html',
})
export class StorageEncryptionComponent implements OnInit, OnDestroy {
  readonly id = idFactory('storage-encryption');
  readonly states = StorageEncryptionState;
  readonly rekeyStates = RepoStorageRekeyState;
  readonly migrationStates = StorageMigrationState;
  readonly migrationPartStates = StorageMigrationPartState;
  readonly unavailableReasons = StorageMigrationUnavailableReason;

  info: StorageEncryptionInfo | null = null;
  diagnostics: StorageEncryptionDiagnosticsInfo | null = null;
  checksum = '';
  isLoading = true;
  hasLoadFailed = false;
  isWorking = false;
  /** Set once the recovery file was downloaded on this page: the confirmation needs it first. */
  hasDownloaded = false;
  actionError: string | null = null;
  repoName = '';
  repoKey: RepoStorageKeyInfo | null = null;
  repoKeyError: string | null = null;
  migration: StorageMigrationInfo | null = null;
  isMigrationWorking = false;
  migrationError: string | null = null;

  private pollingSub: Subscription | null = null;

  constructor(
    private readonly storageEncryptionApi: StorageEncryptionApi,
    private readonly toastService: ToastService,
  ) {}

  get canConfirm(): boolean {
    return this.hasDownloaded && this.checksum.trim().length > 0 && !this.isWorking;
  }

  get canLookUpRepo(): boolean {
    return this.repoName.trim().length > 0 && !this.isWorking;
  }

  get canRekey(): boolean {
    return !!this.repoKey?.keyId && this.repoKey.rekey?.state !== RepoStorageRekeyState.Running && !this.isWorking;
  }

  /** A stopped run resumes; after a completed or failed one the next run copies only what changed (a sync). */
  get migrationStartLabel(): string {
    return this.migration?.migration?.state === StorageMigrationState.Stopped ? 'Resume' : 'Start migration';
  }

  get canStartMigration(): boolean {
    return !!this.migration?.available && !this.migration.running && !this.isMigrationWorking;
  }

  ngOnInit(): void {
    this.load();
    this.loadMigration();
  }

  ngOnDestroy(): void {
    this.stopPolling();
  }

  load(): void {
    firstValueFrom(this.storageEncryptionApi.getStorageEncryption('body', false, silent()))
      .then((info) => {
        this.info = info;
        if (info.state === StorageEncryptionState.Active) {
          this.loadDiagnostics();
        }
      })
      .catch(() => {
        this.hasLoadFailed = true;
        this.toastService.show('The storage encryption could not be loaded', 'error');
      })
      .finally(() => (this.isLoading = false));
  }

  retry(): void {
    this.hasLoadFailed = false;
    this.isLoading = true;
    this.load();
  }

  loadDiagnostics(): void {
    firstValueFrom(this.storageEncryptionApi.getStorageEncryptionDiagnostics('body', false, silent()))
      .then((diagnostics) => (this.diagnostics = diagnostics))
      .catch(() => this.toastService.show('The diagnostics could not be loaded', 'error'));
  }

  generateKey(): void {
    this.run(this.storageEncryptionApi.generateStorageMasterKey('body', false, silent()), 'Master key generated');
  }

  downloadRecoveryFile(): void {
    this.isWorking = true;
    this.actionError = null;
    // The file is text/plain; left to itself the generated client asks for its JSON error type instead and parses
    // the file as JSON, which fails on every download (RPS-2986).
    firstValueFrom(
      this.storageEncryptionApi.downloadStorageRecoveryFile('body', false, {
        ...silent(),
        httpHeaderAccept: 'text/plain',
      }),
    )
      .then((content) => {
        saveBlob(
          new Blob([content], { type: 'text/plain' }),
          `repsy-storage-recovery-${this.info?.pendingKeyId ?? this.info?.keyId ?? 'key'}.txt`,
        );
        this.hasDownloaded = true;
      })
      .catch((error_: HttpErrorResponse) => this.fail(error_, 'The recovery file could not be downloaded'))
      .finally(() => (this.isWorking = false));
  }

  confirmRecovery(): void {
    if (!this.canConfirm) {
      return;
    }
    this.run(
      this.storageEncryptionApi.confirmStorageRecovery({ checksum: this.checksum.trim() }, 'body', false, silent()),
      'Recovery file confirmed: the storage encryption is active',
    );
  }

  startRotation(): void {
    this.hasDownloaded = false;
    this.run(this.storageEncryptionApi.startStorageKeyRotation('body', false, silent()), 'New master key generated');
  }

  confirmRotation(): void {
    if (!this.canConfirm) {
      return;
    }
    this.run(
      this.storageEncryptionApi.confirmStorageKeyRotation({ checksum: this.checksum.trim() }, 'body', false, silent()),
      'Master key rotated',
    );
  }

  cancelRotation(): void {
    this.hasDownloaded = false;
    this.run(this.storageEncryptionApi.cancelStorageKeyRotation('body', false, silent()), 'Rotation cancelled');
  }

  lookUpRepo(): void {
    if (!this.canLookUpRepo) {
      return;
    }
    this.repoKey = null;
    this.runOnRepo(
      this.storageEncryptionApi.getRepoStorageKey(this.repoName.trim(), 'body', false, silent()),
      'The repository could not be found',
    );
  }

  rekeyRepo(): void {
    if (!this.canRekey || !this.repoKey) {
      return;
    }
    this.runOnRepo(
      this.storageEncryptionApi.rekeyRepoStorage(this.repoKey.repoName, 'body', false, silent()),
      'The rekey could not be started',
      'Rekey started: the objects move to the new key in the background',
    );
  }

  loadMigration(): void {
    firstValueFrom(this.storageEncryptionApi.getStorageMigration('body', false, silent()))
      .then((migration) => this.showMigration(migration))
      .catch(() => this.toastService.show('The migration to encrypted storage could not be loaded', 'error'));
  }

  startMigration(): void {
    if (!this.canStartMigration) {
      return;
    }
    this.isMigrationWorking = true;
    this.migrationError = null;
    firstValueFrom(this.storageEncryptionApi.startStorageMigration('body', false, silent()), { defaultValue: null })
      .then(() => this.toastService.show('Migration started: the objects are copied in the background', 'success'))
      .catch((error_: HttpErrorResponse) => this.failMigration(error_, 'The migration could not be started'))
      .finally(() => {
        this.isMigrationWorking = false;
        this.loadMigration();
      });
  }

  stopMigration(): void {
    this.isMigrationWorking = true;
    this.migrationError = null;
    firstValueFrom(this.storageEncryptionApi.stopStorageMigration('body', false, silent()))
      .then((migration) => {
        this.showMigration(migration);
        this.toastService.show('Migration stopped: start it again to resume', 'success');
      })
      .catch((error_: HttpErrorResponse) => {
        this.failMigration(error_, 'The migration could not be stopped');
        this.loadMigration();
      })
      .finally(() => (this.isMigrationWorking = false));
  }

  /** The repository a part copies, or the trash of a repository type. */
  partLabel(part: StorageMigrationPart): string {
    return part.scope === StorageMigrationScope.Trash ? `Trash (${part.repoType})` : (part.repoName ?? part.repoType);
  }

  formatBytes(bytes: number): string {
    return ByteFormatter.formatBytes(bytes);
  }

  private showMigration(migration: StorageMigrationInfo): void {
    this.migration = migration;
    if (migration.running) {
      this.startPolling();
    } else {
      this.stopPolling();
    }
  }

  private startPolling(): void {
    if (this.pollingSub) {
      return;
    }
    this.pollingSub = timer(STORAGE_MIGRATION_POLL_MS, STORAGE_MIGRATION_POLL_MS)
      .pipe(
        switchMap(() => this.storageEncryptionApi.getStorageMigration('body', false, silent())),
        takeWhile((migration) => migration.running, true),
      )
      .subscribe({
        next: (migration) => (this.migration = migration),
        error: () => {
          this.pollingSub = null;
          this.toastService.show('The migration to encrypted storage could not be loaded', 'error');
        },
        complete: () => (this.pollingSub = null),
      });
  }

  private stopPolling(): void {
    this.pollingSub?.unsubscribe();
    this.pollingSub = null;
  }

  private failMigration(res: HttpErrorResponse, fallback: string): void {
    this.migrationError = storageKeyErrorOf(problemCode(res)) ?? problemDetail(res) ?? fallback;
    this.toastService.show(this.migrationError, 'error');
  }

  private runOnRepo(request: Observable<RepoStorageKeyInfo>, fallback: string, success?: string): void {
    this.isWorking = true;
    this.repoKeyError = null;
    firstValueFrom(request)
      .then((repoKey) => {
        this.repoKey = repoKey;
        if (success) {
          this.toastService.show(success, 'success');
        }
      })
      .catch((error_: HttpErrorResponse) => {
        this.repoKeyError = storageKeyErrorOf(problemCode(error_)) ?? problemDetail(error_) ?? fallback;
        this.toastService.show(this.repoKeyError, 'error');
      })
      .finally(() => (this.isWorking = false));
  }

  private run(request: Observable<StorageEncryptionInfo>, success: string): void {
    this.isWorking = true;
    this.actionError = null;
    firstValueFrom(request)
      .then((info) => {
        this.info = info;
        this.checksum = '';
        this.toastService.show(success, 'success');
        if (info.state === StorageEncryptionState.Active) {
          this.loadDiagnostics();
        }
      })
      .catch((error_: HttpErrorResponse) => this.fail(error_, 'The action failed'))
      .finally(() => (this.isWorking = false));
  }

  private fail(res: HttpErrorResponse, fallback: string): void {
    this.actionError = storageKeyErrorOf(problemCode(res)) ?? problemDetail(res) ?? fallback;
    this.toastService.show(this.actionError, 'error');
  }
}
