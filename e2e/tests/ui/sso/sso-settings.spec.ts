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
 * SSO-01 (RPS-2935): the Single sign-on page of an ADMIN against stubs of `GET|PUT|DELETE /api/sso/connection`, so
 * the stack needs neither `SSO_ENCRYPT_KEY` nor an identity provider: setting up an OIDC connection with allowed
 * domains as chips (a public mail domain is warned about), the client secret never shown again, and the removal
 * through the danger modal. Signing in through a real identity provider is SSO-OS 8/9 (RPS-2936).
 */
import type { Route } from '@playwright/test';

import { ERROR_CODES } from '../../../src/error-codes.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import {
  SsoProtocol,
  type SsoConnectionForm,
  type SsoConnectionInfo,
} from '../../../src/ui/stub-models.js';
import { errorBody, type ErrorResponse, fulfillJson } from '../../../src/ui/stub-responses.js';

const CONNECTION_URL = /\/api\/sso\/connection$/;

/** One stored connection, answered and changed by the stubs as the backend would. */
class ConnectionStub {
  info: SsoConnectionInfo | null = null;
  readonly saved: SsoConnectionForm[] = [];

  async handle(route: Route): Promise<void> {
    const method = route.request().method();
    if (method === 'PUT') {
      const form = route.request().postDataJSON() as SsoConnectionForm;
      this.saved.push(form);
      const created = this.info === null;
      this.info = {
        id: '0193c1a0-0000-7000-8000-000000000001',
        protocol: form.protocol,
        enabled: form.enabled,
        requireSso: false,
        issuer: form.issuer,
        clientId: form.clientId,
        clientSecretSet: !!form.clientSecret || (this.info?.clientSecretSet ?? false),
        allowedDomains: form.allowedDomains ?? [],
        createdAt: '2026-12-18T10:00:00Z',
        updatedAt: '2026-12-18T10:00:00Z',
      };
      await fulfillJson<SsoConnectionInfo>(route, created ? 201 : 200, this.info);
      return;
    }
    if (this.info === null) {
      await fulfillJson<ErrorResponse>(
        route,
        404,
        errorBody({ status: 404, code: ERROR_CODES.SSO_CONNECTION_NOT_FOUND }),
      );
      return;
    }
    if (method === 'DELETE') {
      this.info = null;
      await route.fulfill({ status: 204 });
      return;
    }
    await fulfillJson<SsoConnectionInfo>(route, 200, this.info);
  }
}

// @cloud-skip: Repsy Cloud's SSO is an organization's (`/orgs/{org}/settings/sso`), not the instance's.
test.describe('SSO-01 single sign-on settings', { tag: ['@cloud-skip'] }, () => {
  test('an ADMIN sets up an OIDC connection with allowed domains and removes it again', async ({
    adminPage,
  }) => {
    const stub = new ConnectionStub();
    await adminPage.route(CONNECTION_URL, (route) => stub.handle(route));

    await adminPage.goto('/users/sso');
    await expect(adminPage.getByTestId('sso-state')).toHaveText('Not set up');
    await expect(adminPage.getByTestId('sso-redirect-uri')).toContainText(
      '/api/auth/sso/oidc/callback',
    );
    await expect(adminPage.getByTestId('sso-domains-empty')).toBeVisible();

    await adminPage.getByTestId('sso-issuer').fill('https://idp.example.com');
    await adminPage.getByTestId('sso-client-id').fill('repsy');
    await adminPage.getByTestId('sso-client-secret').fill('s3cret');
    await adminPage.getByTestId('sso-domain-input').fill('Example.COM');
    await adminPage.getByTestId('sso-domain-input').press('Enter');
    await adminPage.getByTestId('sso-domain-input').fill('gmail.com');
    await adminPage.getByTestId('sso-domain-add').click();
    await expect(adminPage.getByTestId('sso-domain-name')).toHaveText(['example.com', 'gmail.com']);
    await expect(adminPage.getByTestId('sso-domains-free-mail')).toContainText(
      'gmail.com is a public mail service',
    );
    expect(stub.saved).toHaveLength(0);

    await adminPage.getByRole('button', { name: 'Remove gmail.com' }).click();
    await expect(adminPage.getByTestId('sso-domains-free-mail')).toBeHidden();
    await adminPage.getByTestId('sso-save').click();

    await expect(adminPage.getByTestId('sso-state')).toHaveText('Enabled');
    expect(stub.saved).toEqual([
      expect.objectContaining({
        protocol: SsoProtocol.OIDC,
        enabled: true,
        issuer: 'https://idp.example.com',
        clientId: 'repsy',
        clientSecret: 's3cret',
        allowedDomains: ['example.com'],
      }),
    ]);
    expect(stub.saved[0]).not.toHaveProperty('requireSso');

    // The secret never comes back: after a reload the field is empty and only says that one is stored.
    await adminPage.reload();
    await expect(adminPage.getByTestId('sso-client-secret')).toHaveValue('');
    await expect(adminPage.getByTestId('sso-client-secret-state')).toHaveText(
      'A secret is saved. It is never shown again.',
    );
    await expect(adminPage.getByTestId('sso-domain-name')).toHaveText(['example.com']);

    await adminPage.getByTestId('sso-remove').click();
    await adminPage.getByTestId('danger-modal-confirm').click();
    await expect(adminPage.getByTestId('sso-state')).toHaveText('Not set up');
    expect(stub.info).toBeNull();
  });
});
