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
import { Component, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom, Observable } from 'rxjs';

import {
  StorageEncryptionApi,
  StorageEncryptionDiagnosticsInfo,
  StorageEncryptionInfo,
  StorageEncryptionState,
} from '../../../../generated/api';
import { ERROR_CODES } from '../../../shared/constants/error-codes';
import { problemCode, problemDetail } from '../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../shared/interceptors/error-handler.interceptor';
import { idFactory } from '../../../shared/utils/unique-id';
import { ToastService } from '../../shared/components/toast/toast.service';
import { saveBlob } from '../../shared/utils/save-blob.utils';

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
    default:
      return null;
  }
}

/**
 * The key page of the storage encryption (RPS-2951), for the ADMINs: the state of the master key, its first setup
 * (generate the key, download the recovery file, confirm it with the checksum the file states) and the diagnostics.
 * The master key leaves the server only as the recovery file; the page never shows it.
 */
@Component({
  selector: 'app-storage-encryption',
  imports: [DatePipe, FormsModule],
  templateUrl: './storage-encryption.component.html',
})
export class StorageEncryptionComponent implements OnInit {
  readonly id = idFactory('storage-encryption');
  readonly states = StorageEncryptionState;

  info: StorageEncryptionInfo | null = null;
  diagnostics: StorageEncryptionDiagnosticsInfo | null = null;
  checksum = '';
  isLoading = true;
  hasLoadFailed = false;
  isWorking = false;
  /** Set once the recovery file was downloaded on this page: the confirmation needs it first. */
  hasDownloaded = false;
  actionError: string | null = null;

  constructor(
    private readonly storageEncryptionApi: StorageEncryptionApi,
    private readonly toastService: ToastService,
  ) {}

  get canConfirm(): boolean {
    return this.hasDownloaded && this.checksum.trim().length > 0 && !this.isWorking;
  }

  ngOnInit(): void {
    this.load();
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
    firstValueFrom(this.storageEncryptionApi.downloadStorageRecoveryFile('body', false, silent()))
      .then((content) => {
        saveBlob(
          new Blob([content], { type: 'text/plain' }),
          `repsy-storage-recovery-${this.info?.keyId ?? 'key'}.txt`,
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
