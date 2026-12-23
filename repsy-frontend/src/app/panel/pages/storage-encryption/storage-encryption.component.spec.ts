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
import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import {
  DatabaseBackupsApi,
  RepoStorageKeyInfo,
  RepoStorageRekeyState,
  StorageEncryptionApi,
  StorageEncryptionDiagnosticsInfo,
  StorageEncryptionInfo,
  StorageEncryptionState,
} from '../../../../generated/api';
import { ToastService } from '../../shared/components/toast/toast.service';
import { StorageEncryptionComponent, storageKeyErrorOf } from './storage-encryption.component';

const ACTIVE: StorageEncryptionInfo = {
  enabled: true,
  state: StorageEncryptionState.Active,
  keyId: 'mk-0123456789abcdef',
  source: 'ENVIRONMENT',
  createdAt: '2026-12-23T10:00:00Z',
  recoveryConfirmedAt: '2026-12-23T10:00:00Z',
};

const SETUP: StorageEncryptionInfo = { enabled: true, state: StorageEncryptionState.SetupRequired };

const PENDING: StorageEncryptionInfo = {
  ...ACTIVE,
  state: StorageEncryptionState.RecoveryPending,
  source: 'PANEL',
  recoveryConfirmedAt: undefined,
};

const PANEL: StorageEncryptionInfo = { ...ACTIVE, source: 'PANEL' };

const ROTATING: StorageEncryptionInfo = { ...PANEL, pendingKeyId: 'mk-fedcba9876543210' };

const REPO_KEY: RepoStorageKeyInfo = {
  repoName: 'releases',
  keyId: '0193c1a0-0000-7000-8000-000000000001',
  createdAt: '2026-12-23T10:00:00Z',
};

const REKEYING: RepoStorageKeyInfo = {
  ...REPO_KEY,
  keyId: '0193c1a0-0000-7000-8000-000000000002',
  rekey: {
    state: RepoStorageRekeyState.Running,
    previousKeyId: '0193c1a0-0000-7000-8000-000000000001',
    newKeyId: '0193c1a0-0000-7000-8000-000000000002',
    movedObjects: 12,
    startedAt: '2026-12-23T11:00:00Z',
  },
};

const DIAGNOSTICS: StorageEncryptionDiagnosticsInfo = {
  keyId: 'mk-0123456789abcdef',
  masterKeys: [{ keyId: 'mk-0123456789abcdef', repoCount: 3 }, { repoCount: 1 }],
  sample: {
    repoName: 'releases',
    formatVersion: 1,
    algorithmId: 1,
    repoKeyId: '0193c1a0-0000-7000-8000-000000000001',
  },
};

const problem = (status: number, code: string): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: { status, code, detail: `detail of ${code}` } });

describe('StorageEncryptionComponent', () => {
  let api: jasmine.SpyObj<StorageEncryptionApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let backupsApi: jasmine.SpyObj<DatabaseBackupsApi>;
  let fixture: ComponentFixture<StorageEncryptionComponent>;

  async function create(): Promise<void> {
    fixture = TestBed.createComponent(StorageEncryptionComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function query<T extends HTMLElement = HTMLElement>(testId: string): T | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  beforeEach(() => {
    api = jasmine.createSpyObj<StorageEncryptionApi>('StorageEncryptionApi', [
      'getStorageEncryption',
      'getStorageEncryptionDiagnostics',
      'generateStorageMasterKey',
      'downloadStorageRecoveryFile',
      'confirmStorageRecovery',
      'startStorageKeyRotation',
      'confirmStorageKeyRotation',
      'cancelStorageKeyRotation',
      'getRepoStorageKey',
      'rekeyRepoStorage',
    ]);
    api.getStorageEncryption.and.returnValue(of(ACTIVE) as never);
    api.getStorageEncryptionDiagnostics.and.returnValue(of(DIAGNOSTICS) as never);
    api.downloadStorageRecoveryFile.and.returnValue(of('key-id: mk-0123456789abcdef\n') as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    backupsApi = jasmine.createSpyObj<DatabaseBackupsApi>('DatabaseBackupsApi', ['getDatabaseBackups']);
    backupsApi.getDatabaseBackups.and.returnValue(
      of({ enabled: false, running: false, dialect: 'h2', schedule: '0 30 2 * * *', keep: 7, backups: [] }) as never,
    );
    TestBed.configureTestingModule({
      imports: [StorageEncryptionComponent],
      providers: [
        { provide: StorageEncryptionApi, useValue: api },
        { provide: DatabaseBackupsApi, useValue: backupsApi },
        { provide: ToastService, useValue: toast },
      ],
    });
    spyOn(URL, 'createObjectURL').and.returnValue('blob:recovery');
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click');
  });

  it('shows an active key with its id and the diagnostics, never the key', async () => {
    await create();

    expect(query('storage-encryption-state')!.textContent!.trim()).toBe('Active');
    expect(query('storage-encryption-key-id')!.textContent).toContain('mk-0123456789abcdef');
    expect(fixture.nativeElement.querySelectorAll('[data-testid="storage-encryption-usage"]')).toHaveSize(2);
    expect(query('storage-encryption-diagnostics')!.textContent).toContain('not marked yet');
    expect(query('storage-encryption-sample')!.textContent).toContain('releases');
  });

  it('reports a sample object that could not be read', async () => {
    api.getStorageEncryptionDiagnostics.and.returnValue(
      of({ masterKeys: [], sampleError: 'The object is not encrypted (no header)' }) as never,
    );
    await create();

    expect(query('storage-encryption-sample-error')!.textContent).toContain('no header');
    expect(query('storage-encryption-diagnostics')!.textContent).toContain('No repository');
  });

  it('says how to turn the encryption on while it is off', async () => {
    api.getStorageEncryption.and.returnValue(of({ enabled: false, state: StorageEncryptionState.Disabled }) as never);
    await create();

    expect(query('storage-encryption-state')!.textContent!.trim()).toBe('Off');
    expect(query('storage-encryption-disabled')!.textContent).toContain('STORAGE_ENCRYPTION_ENABLED');
    expect(api.getStorageEncryptionDiagnostics).not.toHaveBeenCalled();
  });

  it('generates the key, then confirms only after the recovery file was downloaded', async () => {
    api.getStorageEncryption.and.returnValue(of(SETUP) as never);
    api.generateStorageMasterKey.and.returnValue(of(PENDING) as never);
    api.confirmStorageRecovery.and.returnValue(of(ACTIVE) as never);
    await create();

    expect(query('storage-encryption-key-file-note')!.textContent).toContain('not a stolen');
    query('storage-encryption-generate')!.click();
    await settle();
    expect(query('storage-encryption-state')!.textContent!.trim()).toBe('Recovery file not confirmed');
    expect(query<HTMLInputElement>('storage-encryption-checksum')!.disabled).toBeTrue();
    expect(query<HTMLButtonElement>('storage-encryption-confirm')!.disabled).toBeTrue();

    query('storage-encryption-download')!.click();
    await settle();
    expect(HTMLAnchorElement.prototype.click).toHaveBeenCalled();
    expect(fixture.componentInstance.hasDownloaded).toBeTrue();

    const input = query<HTMLInputElement>('storage-encryption-checksum')!;
    input.value = ' ab12-cd34-ef56 ';
    input.dispatchEvent(new Event('input'));
    await settle();
    query('storage-encryption-confirm')!.click();
    await settle();

    expect(api.confirmStorageRecovery.calls.mostRecent().args[0]).toEqual({ checksum: 'ab12-cd34-ef56' });
    expect(query('storage-encryption-state')!.textContent!.trim()).toBe('Active');
    expect(api.getStorageEncryptionDiagnostics).toHaveBeenCalled();
    expect(toast.show).toHaveBeenCalledWith('Recovery file confirmed: the storage encryption is active', 'success');
  });

  it('keeps a refused checksum on the page', async () => {
    api.getStorageEncryption.and.returnValue(of(PENDING) as never);
    api.confirmStorageRecovery.and.returnValue(throwError(() => problem(400, 'storageRecoveryChecksumMismatch')));
    await create();
    fixture.componentInstance.hasDownloaded = true;
    fixture.componentInstance.checksum = '0000-0000-0000';
    fixture.componentInstance.confirmRecovery();
    await settle();

    expect(query('storage-encryption-error')!.textContent).toContain('does not match');
    expect(query('storage-encryption-state')!.textContent!.trim()).toBe('Recovery file not confirmed');
  });

  it('does not confirm before the download', async () => {
    api.getStorageEncryption.and.returnValue(of(PENDING) as never);
    await create();
    fixture.componentInstance.checksum = 'ab12-cd34-ef56';
    fixture.componentInstance.confirmRecovery();

    expect(api.confirmStorageRecovery).not.toHaveBeenCalled();
  });

  it('reports a download that failed', async () => {
    api.downloadStorageRecoveryFile.and.returnValue(throwError(() => problem(503, 'storageEncryptionSetupRequired')));
    await create();
    query('storage-encryption-download')!.click();
    await settle();

    expect(query('storage-encryption-error')!.textContent).toContain('No master key');
    expect(fixture.componentInstance.hasDownloaded).toBeFalse();
  });

  it('offers to retry when the state could not be loaded', async () => {
    api.getStorageEncryption.and.returnValue(throwError(() => problem(500, 'errorOccurred')));
    await create();
    expect(query('storage-encryption-load-failed')).not.toBeNull();

    api.getStorageEncryption.and.returnValue(of(SETUP) as never);
    query('storage-encryption-retry')!.click();
    await settle();
    expect(query('storage-encryption-generate')).not.toBeNull();
  });

  it('names the refusals of the key page', () => {
    expect(storageKeyErrorOf('storageMasterKeyExists')).toContain('already set up');
    expect(storageKeyErrorOf('errorOccurred')).toBeNull();
  });

  describe('rotation (RPS-2952)', () => {
    it('explains the rotation of a key from STORAGE_ENCRYPT_KEY instead of offering it', async () => {
      await create();

      expect(query('storage-encryption-rotation-environment')!.textContent).toContain('STORAGE_ENCRYPT_KEY_PREVIOUS');
      expect(query('storage-encryption-rotation-start')).toBeNull();
    });

    it('rotates a generated key once the new recovery file is confirmed', async () => {
      api.getStorageEncryption.and.returnValue(of(PANEL) as never);
      api.startStorageKeyRotation.and.returnValue(of(ROTATING) as never);
      api.confirmStorageKeyRotation.and.returnValue(
        of({ ...PANEL, keyId: 'mk-fedcba9876543210' } as StorageEncryptionInfo) as never,
      );
      await create();

      query('storage-encryption-rotation-start')!.click();
      await settle();
      expect(query('storage-encryption-rotation-pending')!.textContent).toContain('mk-fedcba9876543210');
      expect(query<HTMLButtonElement>('storage-encryption-rotation-confirm')!.disabled).toBeTrue();

      query('storage-encryption-rotation-download')!.click();
      await settle();
      const anchor = (HTMLAnchorElement.prototype.click as jasmine.Spy).calls.mostRecent().object as HTMLAnchorElement;
      expect(anchor.download).toBe('repsy-storage-recovery-mk-fedcba9876543210.txt');

      const input = query<HTMLInputElement>('storage-encryption-rotation-checksum')!;
      input.value = 'ab12-cd34-ef56';
      input.dispatchEvent(new Event('input'));
      await settle();
      query('storage-encryption-rotation-confirm')!.click();
      await settle();

      expect(api.confirmStorageKeyRotation.calls.mostRecent().args[0]).toEqual({ checksum: 'ab12-cd34-ef56' });
      expect(query('storage-encryption-key-id')!.textContent).toContain('mk-fedcba9876543210');
      expect(query('storage-encryption-rotation-start')).not.toBeNull();
      expect(toast.show).toHaveBeenCalledWith('Master key rotated', 'success');
    });

    it('does not rotate before the download', async () => {
      api.getStorageEncryption.and.returnValue(of(ROTATING) as never);
      await create();
      fixture.componentInstance.checksum = 'ab12-cd34-ef56';
      fixture.componentInstance.confirmRotation();

      expect(api.confirmStorageKeyRotation).not.toHaveBeenCalled();
    });

    it('cancels a waiting rotation', async () => {
      api.getStorageEncryption.and.returnValue(of(ROTATING) as never);
      api.cancelStorageKeyRotation.and.returnValue(of(PANEL) as never);
      await create();

      query('storage-encryption-rotation-cancel')!.click();
      await settle();

      expect(query('storage-encryption-rotation-pending')).toBeNull();
      expect(toast.show).toHaveBeenCalledWith('Rotation cancelled', 'success');
    });

    it('reports a rotation the server refused', async () => {
      api.getStorageEncryption.and.returnValue(of(PANEL) as never);
      api.startStorageKeyRotation.and.returnValue(throwError(() => problem(409, 'storageMasterKeyFromEnvironment')));
      await create();

      query('storage-encryption-rotation-start')!.click();
      await settle();

      expect(query('storage-encryption-error')!.textContent).toContain('STORAGE_ENCRYPT_KEY_PREVIOUS');
    });
  });

  describe('repository rekey (RPS-2952)', () => {
    async function lookUp(name: string): Promise<void> {
      const input = query<HTMLInputElement>('storage-encryption-repo-name')!;
      input.value = name;
      input.dispatchEvent(new Event('input'));
      await settle();
      query('storage-encryption-repo-show')!.click();
      await settle();
    }

    it('shows the key of a repository and starts its rekey', async () => {
      api.getRepoStorageKey.and.returnValue(of(REPO_KEY) as never);
      api.rekeyRepoStorage.and.returnValue(of(REKEYING) as never);
      await create();
      expect(query<HTMLButtonElement>('storage-encryption-repo-show')!.disabled).toBeTrue();

      await lookUp(' releases ');
      expect(api.getRepoStorageKey.calls.mostRecent().args[0]).toBe('releases');
      expect(query('storage-encryption-repo-key-id')!.textContent).toContain(REPO_KEY.keyId!);
      expect(query('storage-encryption-rekey-state')).toBeNull();

      query('storage-encryption-rekey-start')!.click();
      await settle();

      expect(api.rekeyRepoStorage.calls.mostRecent().args[0]).toBe('releases');
      expect(query('storage-encryption-rekey-state')!.textContent).toContain('12 objects moved');
      expect(query<HTMLButtonElement>('storage-encryption-rekey-start')!.disabled).toBeTrue();
    });

    it('shows a finished rekey and offers the next one', async () => {
      api.getRepoStorageKey.and.returnValue(
        of({
          ...REKEYING,
          rekey: { ...REKEYING.rekey!, state: RepoStorageRekeyState.Done, finishedAt: '2026-12-23T12:00:00Z' },
        }) as never,
      );
      await create();
      await lookUp('releases');

      expect(query('storage-encryption-rekey-state')!.textContent).toContain('Finished');
      expect(query<HTMLButtonElement>('storage-encryption-rekey-start')!.disabled).toBeFalse();
    });

    it('does not rekey a repository without a key', async () => {
      api.getRepoStorageKey.and.returnValue(of({ repoName: 'empty' }) as never);
      await create();
      await lookUp('empty');

      expect(query('storage-encryption-repo-key-id')!.textContent).toContain('None yet');
      expect(query<HTMLButtonElement>('storage-encryption-rekey-start')!.disabled).toBeTrue();
      fixture.componentInstance.rekeyRepo();
      expect(api.rekeyRepoStorage).not.toHaveBeenCalled();
    });

    it('reports a refused rekey and an unknown repository', async () => {
      api.getRepoStorageKey.and.returnValue(of(REPO_KEY) as never);
      api.rekeyRepoStorage.and.returnValue(throwError(() => problem(409, 'storageRekeyRunning')));
      await create();
      await lookUp('releases');
      query('storage-encryption-rekey-start')!.click();
      await settle();
      expect(query('storage-encryption-repo-error')!.textContent).toContain('already running');

      api.getRepoStorageKey.and.returnValue(throwError(() => problem(404, 'repoNotFound')));
      await lookUp('missing');
      expect(query('storage-encryption-repo-error')!.textContent).toContain('detail of repoNotFound');
    });

    it('is not offered while the encryption is not active', async () => {
      api.getStorageEncryption.and.returnValue(of(SETUP) as never);
      await create();

      expect(query('storage-encryption-rekey')).toBeNull();
    });
  });

  it('names the refusals of the rotation and the rekey', () => {
    expect(storageKeyErrorOf('storageKeyRotationPending')).toContain('Reload');
    expect(storageKeyErrorOf('storageKeyRotationNotPending')).toContain('Reload');
    expect(storageKeyErrorOf('storageRepoKeyMissing')).toContain('stored nothing');
  });
});
