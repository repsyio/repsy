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
/**
 * KEY-01 (RPS-2951): the storage encryption key page of an ADMIN against stubs of `/api/storage-encryption`, so
 * the stack needs no encryption and no key: the first setup cannot finish before the recovery file is downloaded
 * and its checksum typed back, a wrong checksum is refused, and the active key shows its diagnostics. The real
 * first setup, wrong key and recovery are `StorageMasterKeyIT` in the backend.
 */
import type { Route } from '@playwright/test';

import { ERROR_CODES } from '../../../src/error-codes.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import {
  StorageEncryptionState,
  StorageMasterKeySource,
  type StorageEncryptionDiagnosticsInfo,
  type StorageEncryptionInfo,
  type StorageRecoveryConfirmForm,
} from '../../../src/ui/stub-models.js';
import {
  errorBody,
  type ErrorResponse,
  fulfillJson,
  fulfillText,
} from '../../../src/ui/stub-responses.js';

const STORAGE_ENCRYPTION_URL = /\/api\/storage-encryption(\/.*)?$/;
const KEY_ID = 'mk-0123456789abcdef';
// Not a key: the stubs never see one, and the page never shows the file's content.
const CHECKSUM = 'abcd-ef01-2345';

/** One installation's key, answered and changed by the stubs as the backend would. */
class KeyStub {
  info: StorageEncryptionInfo = { enabled: true, state: StorageEncryptionState.SETUP_REQUIRED };
  readonly confirmed: StorageRecoveryConfirmForm[] = [];
  downloads = 0;

  async handle(route: Route): Promise<void> {
    const request = route.request();
    const path = new URL(request.url()).pathname.replace(/^.*\/api\/storage-encryption/, '');
    if (request.method() === 'POST' && path === '/actions/generate-key') {
      this.info = {
        enabled: true,
        state: StorageEncryptionState.RECOVERY_PENDING,
        keyId: KEY_ID,
        source: StorageMasterKeySource.PANEL,
        createdAt: '2026-12-23T10:00:00Z',
      };
      await fulfillJson<StorageEncryptionInfo>(route, 200, this.info);
      return;
    }
    if (request.method() === 'GET' && path === '/recovery-file') {
      this.downloads++;
      await fulfillText(route, 200, `key-id: ${KEY_ID}\nchecksum: ${CHECKSUM}\n`, 'text/plain', {
        'Content-Disposition': `attachment; filename="repsy-storage-recovery-${KEY_ID}.txt"`,
        'Cache-Control': 'no-store',
      });
      return;
    }
    if (request.method() === 'POST' && path === '/actions/confirm-recovery') {
      const form = request.postDataJSON() as StorageRecoveryConfirmForm;
      this.confirmed.push(form);
      if (form.checksum !== CHECKSUM) {
        await fulfillJson<ErrorResponse>(
          route,
          400,
          errorBody({ status: 400, code: ERROR_CODES.STORAGE_RECOVERY_CHECKSUM_MISMATCH }),
        );
        return;
      }
      this.info = {
        ...this.info,
        state: StorageEncryptionState.ACTIVE,
        recoveryConfirmedAt: '2026-12-23T10:05:00Z',
      };
      await fulfillJson<StorageEncryptionInfo>(route, 200, this.info);
      return;
    }
    if (request.method() === 'GET' && path === '/diagnostics') {
      await fulfillJson<StorageEncryptionDiagnosticsInfo>(route, 200, {
        keyId: KEY_ID,
        masterKeys: [{ keyId: KEY_ID, repoCount: 3 }],
        sample: { repoName: 'maven-releases', formatVersion: 1, algorithmId: 1, repoKeyId: 'rk-1' },
      });
      return;
    }
    await fulfillJson<StorageEncryptionInfo>(route, 200, this.info);
  }
}

// @cloud-skip: Repsy Cloud's storage is always encrypted with a key the operator holds; it has no key page.
test.describe('KEY-01 storage encryption key page', { tag: ['@cloud-skip'] }, () => {
  test('an ADMIN generates the master key and confirms its recovery file before it is active', async ({
    adminPage,
    pageErrors,
  }) => {
    pageErrors.allowToast(
      'The checksum does not match the recovery file of this key. Copy it from the file you saved.',
      'by design: the spec types a wrong checksum first',
    );
    const stub = new KeyStub();
    await adminPage.route(STORAGE_ENCRYPTION_URL, (route) => stub.handle(route));

    await adminPage.goto('/security/storage-encryption');
    await expect(adminPage.getByTestId('storage-encryption-state')).toHaveText('Not set up');
    await expect(adminPage.getByTestId('storage-encryption-key-file-note')).toContainText(
      'not a stolen disk',
    );
    // RPS-2970: the stubs leave /api/storage-migration to the stack, which sets no STORAGE_MIGRATION_TARGET.
    await expect(adminPage.getByTestId('storage-encryption-migration-unavailable')).toContainText(
      'STORAGE_MIGRATION_TARGET',
    );

    await adminPage.getByTestId('storage-encryption-generate').click();
    await expect(adminPage.getByTestId('storage-encryption-state')).toHaveText(
      'Recovery file not confirmed',
    );
    // The checksum can only be typed once the file is saved.
    await expect(adminPage.getByTestId('storage-encryption-checksum')).toBeDisabled();

    const download = adminPage.waitForEvent('download');
    await adminPage.getByTestId('storage-encryption-download').click();
    expect((await download).suggestedFilename()).toBe(`repsy-storage-recovery-${KEY_ID}.txt`);
    expect(stub.downloads).toBe(1);

    await adminPage.getByTestId('storage-encryption-checksum').fill('0000-0000-0000');
    await adminPage.getByTestId('storage-encryption-confirm').click();
    await expect(adminPage.getByTestId('storage-encryption-error')).toContainText(
      'The checksum does not match',
    );
    await expect(adminPage.getByTestId('storage-encryption-state')).toHaveText(
      'Recovery file not confirmed',
    );

    await adminPage.getByTestId('storage-encryption-checksum').fill(` ${CHECKSUM} `);
    await adminPage.getByTestId('storage-encryption-confirm').click();
    await expect(adminPage.getByTestId('storage-encryption-state')).toHaveText('Active');
    expect(stub.confirmed.map((form) => form.checksum)).toEqual(['0000-0000-0000', CHECKSUM]);

    await expect(adminPage.getByTestId('storage-encryption-key-id')).toHaveText(KEY_ID);
    await expect(adminPage.getByTestId('storage-encryption-usage')).toHaveText([
      new RegExp(`${KEY_ID}\\s*3`),
    ]);
    await expect(adminPage.getByTestId('storage-encryption-sample')).toContainText(
      'A stored object of maven-releases: format version 1',
    );
  });
});
