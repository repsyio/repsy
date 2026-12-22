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
 * SSO-03 (RPS-2935): Require SSO, the access rules and the users single sign-on manages, against stubs of the
 * connection, its access rules, the teams and the users list, so the stack needs no identity provider:
 *  - Require SSO goes through a confirmation that names the break-glass and SSO_DISABLED, and a refusal of the last
 *    local ADMIN stays on the page;
 *  - an access rule is added, changed and deleted;
 *  - the users page marks the managed and suspended users, hides their password reset while SSO is required, and
 *    suspends one through the danger modal.
 * The rules taking effect at a real sign-in are SSO-OS 8/9 (RPS-2936).
 */
import type { Page, Route } from '@playwright/test';

import { ERROR_CODES } from '../../../src/error-codes.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import {
  SsoAccessRuleRole,
  SsoProtocol,
  type PagedModelTeamItem,
  type PagedModelUserResponse,
  type SsoAccessRuleForm,
  type SsoAccessRuleInfo,
  type SsoConnectionForm,
  type SsoConnectionInfo,
  type UserResponse,
  UserRole,
} from '../../../src/ui/stub-models.js';
import { errorBody, type ErrorResponse, fulfillJson } from '../../../src/ui/stub-responses.js';

const NOW = '2026-12-20T10:00:00Z';

/** The stored connection: a PUT changes it, unless `refuseRequire` says the last local ADMIN would go. */
class ConnectionStub {
  info: SsoConnectionInfo = {
    id: '0193c1a0-0000-7000-8000-000000000001',
    protocol: SsoProtocol.OIDC,
    enabled: true,
    requireSso: false,
    issuer: 'https://idp.example.com',
    clientId: 'repsy',
    clientSecretSet: true,
    allowedDomains: ['example.com'],
    createdAt: NOW,
    updatedAt: NOW,
  };
  refuseRequire = false;
  readonly saved: SsoConnectionForm[] = [];

  async handle(route: Route): Promise<void> {
    if (route.request().method() !== 'PUT') {
      await fulfillJson<SsoConnectionInfo>(route, 200, this.info);
      return;
    }
    const form = route.request().postDataJSON() as SsoConnectionForm;
    this.saved.push(form);
    if (form.requireSso && this.refuseRequire) {
      await fulfillJson<ErrorResponse>(
        route,
        409,
        errorBody({ status: 409, code: ERROR_CODES.SSO_LAST_LOCAL_ADMIN }),
      );
      return;
    }
    this.info = {
      ...this.info,
      enabled: form.enabled,
      requireSso: form.requireSso ?? this.info.requireSso,
    };
    await fulfillJson<SsoConnectionInfo>(route, 200, this.info);
  }
}

/** The access rules, kept in a list as the backend would. */
class AccessRulesStub {
  rules: SsoAccessRuleInfo[] = [];
  private next = 1;

  async handle(route: Route): Promise<void> {
    const request = route.request();
    const ruleId = /\/access-rules\/([^/?]+)$/.exec(request.url())?.[1];
    switch (request.method()) {
      case 'POST': {
        const form = request.postDataJSON() as SsoAccessRuleForm;
        if (
          this.rules.some(
            (r) => r.group === form.group && r.team === form.team && r.role === form.role,
          )
        ) {
          await fulfillJson<ErrorResponse>(
            route,
            409,
            errorBody({ status: 409, code: ERROR_CODES.SSO_ACCESS_RULE_EXISTS }),
          );
          return;
        }
        const rule = { id: `rule-${this.next++}`, ...form, createdAt: NOW, updatedAt: NOW };
        this.rules.push(rule);
        await fulfillJson<SsoAccessRuleInfo>(route, 201, rule);
        return;
      }
      case 'PUT': {
        const form = request.postDataJSON() as SsoAccessRuleForm;
        this.rules = this.rules.map((r) => (r.id === ruleId ? { ...r, ...form } : r));
        await fulfillJson<SsoAccessRuleInfo>(
          route,
          200,
          this.rules.find((r) => r.id === ruleId)!,
        );
        return;
      }
      case 'DELETE':
        this.rules = this.rules.filter((r) => r.id !== ruleId);
        await route.fulfill({ status: 204 });
        return;
      default:
        await fulfillJson<SsoAccessRuleInfo[]>(route, 200, this.rules);
    }
  }
}

const TEAMS: PagedModelTeamItem = {
  content: [{ slug: 'backend', name: 'Backend', createdAt: NOW }],
  page: { size: 100, number: 0, totalElements: 1, totalPages: 1 },
};

async function stubSettings(
  page: Page,
  connection: ConnectionStub,
  rules: AccessRulesStub,
): Promise<void> {
  await page.route(/\/api\/sso\/connection$/, (route) => connection.handle(route));
  await page.route(/\/api\/sso\/connection\/access-rules(\/[^/?]+)?$/, (route) =>
    rules.handle(route),
  );
  await page.route(/\/api\/teams(\?.*)?$/, (route) =>
    fulfillJson<PagedModelTeamItem>(route, 200, TEAMS),
  );
}

// @cloud-skip: Repsy Cloud's SSO is an organization's (`/orgs/{org}/settings/sso`), and Cloud has no Users page.
test.describe('SSO-03 require SSO, access rules and SSO users', { tag: ['@cloud-skip'] }, () => {
  test('an ADMIN requires SSO after the break-glass confirmation, and is told when no ADMIN keeps a password', async ({
    adminPage,
    pageErrors,
  }) => {
    pageErrors.allowToast(
      'Requiring single sign-on needs an ADMIN with a password, who can still sign in when the identity provider ' +
        'is down. Give an ADMIN a password first.',
      'by design: the case is the refusal of the last local ADMIN (RPS-2963)',
    );
    const connection = new ConnectionStub();
    await stubSettings(adminPage, connection, new AccessRulesStub());
    connection.refuseRequire = true;

    await adminPage.goto('/users/sso');
    await expect(adminPage.getByTestId('sso-require-state')).toHaveText('Optional');

    await adminPage.getByTestId('sso-require-on').click();
    await expect(adminPage.getByTestId('danger-modal')).toContainText('break-glass');
    await expect(adminPage.getByTestId('danger-modal')).toContainText('SSO_DISABLED=true');
    await adminPage.getByTestId('danger-modal-confirm').click();
    await expect(adminPage.getByTestId('sso-require-error')).toContainText(
      'Give an ADMIN a password first',
    );
    await expect(adminPage.getByTestId('sso-require-state')).toHaveText('Optional');

    connection.refuseRequire = false;
    await adminPage.getByTestId('sso-require-on').click();
    await adminPage.getByTestId('danger-modal-confirm').click();
    await expect(adminPage.getByTestId('sso-require-state')).toHaveText('Required');
    await expect(adminPage.getByTestId('sso-require-error')).toBeHidden();
    expect(connection.saved.at(-1)).toEqual(
      expect.objectContaining({ requireSso: true, issuer: 'https://idp.example.com' }),
    );

    await adminPage.getByTestId('sso-require-off').click();
    await expect(adminPage.getByTestId('sso-require-state')).toHaveText('Optional');
  });

  test('an ADMIN adds, changes and deletes an access rule', async ({ adminPage }) => {
    const rules = new AccessRulesStub();
    await stubSettings(adminPage, new ConnectionStub(), rules);

    await adminPage.goto('/users/sso');
    await expect(adminPage.getByTestId('sso-access-rules-empty')).toBeVisible();

    await adminPage.getByTestId('sso-access-rule-group-input').fill('engineering');
    await adminPage
      .getByTestId('sso-access-rule-target-select')
      .selectOption({ label: 'Team Backend' });
    await adminPage.getByTestId('sso-access-rule-save').click();
    await expect(adminPage.getByTestId('sso-access-rule-target')).toHaveText(['Team Backend']);
    expect(rules.rules).toEqual([
      expect.objectContaining({ group: 'engineering', team: 'backend', role: null }),
    ]);

    // The same rule again is refused, and the reason stays on the form.
    await adminPage.getByTestId('sso-access-rule-group-input').fill('engineering');
    await adminPage
      .getByTestId('sso-access-rule-target-select')
      .selectOption({ label: 'Team Backend' });
    await adminPage.getByTestId('sso-access-rule-save').click();
    await expect(adminPage.getByTestId('sso-access-rule-error')).toContainText('already exists');

    await adminPage.getByTestId('sso-access-rule-edit').click();
    await adminPage
      .getByTestId('sso-access-rule-target-select')
      .selectOption({ label: 'ADMIN role' });
    await expect(adminPage.getByTestId('sso-access-rule-admin-warning')).toBeVisible();
    await adminPage.getByTestId('sso-access-rule-save').click();
    await expect(adminPage.getByTestId('sso-access-rule-target')).toHaveText(['ADMIN role']);
    expect(rules.rules[0]).toEqual(
      expect.objectContaining({ team: null, role: SsoAccessRuleRole.ADMIN }),
    );

    await adminPage.getByTestId('sso-access-rule-delete').click();
    await adminPage.getByTestId('danger-modal-confirm').click();
    await expect(adminPage.getByTestId('sso-access-rules-empty')).toBeVisible();
    expect(rules.rules).toHaveLength(0);
  });

  test('the users page marks the SSO users, hides their password reset and suspends one', async ({
    adminPage,
  }) => {
    const connection = new ConnectionStub();
    connection.info = { ...connection.info, requireSso: true };
    await adminPage.route(/\/api\/sso\/connection$/, (route) => connection.handle(route));
    const users: UserResponse[] = [
      {
        id: 'u-1',
        username: 'sso-alice',
        role: UserRole.USER,
        createdAt: NOW,
        lastLoginAt: NOW,
        ssoManaged: true,
      },
      {
        id: 'u-2',
        username: 'sso-bob',
        role: UserRole.USER,
        createdAt: NOW,
        lastLoginAt: NOW,
        ssoManaged: true,
        suspendedAt: NOW,
      },
      {
        id: 'u-3',
        username: 'local-admin',
        role: UserRole.ADMIN,
        createdAt: NOW,
        lastLoginAt: NOW,
      },
    ];
    const suspended: string[] = [];
    await adminPage.route(/\/api\/users(\?.*)?$/, (route) =>
      fulfillJson<PagedModelUserResponse>(route, 200, {
        content: users,
        page: { size: 10, number: 0, totalElements: users.length, totalPages: 1 },
      }),
    );
    await adminPage.route(/\/api\/users\/admin-count$/, (route) =>
      fulfillJson<number>(route, 200, 1),
    );
    await adminPage.route(/\/api\/users\/[^/]+\/actions\/suspend$/, async (route) => {
      const userId = /\/users\/([^/]+)\//.exec(route.request().url())![1];
      suspended.push(userId);
      const user = users.find((u) => u.id === userId)!;
      user.suspendedAt = NOW;
      await fulfillJson<UserResponse>(route, 200, user);
    });

    await adminPage.goto('/users');
    const alice = adminPage.getByTestId('user-row-sso-alice');
    const bob = adminPage.getByTestId('user-row-sso-bob');
    const admin = adminPage.getByTestId('user-row-local-admin');
    await expect(alice.getByTestId('row-sso')).toBeVisible();
    await expect(alice.getByTestId('row-suspended')).toHaveCount(0);
    await expect(bob.getByTestId('row-suspended')).toBeVisible();
    await expect(admin.getByTestId('row-sso')).toHaveCount(0);
    await expect(alice.getByTestId('row-reset-password')).toHaveCount(0);
    await expect(admin.getByTestId('row-reset-password')).toBeVisible();

    await alice.getByTestId('dropdown-toggle').click();
    await alice.getByTestId('row-suspend').click();
    await expect(adminPage.getByTestId('danger-modal')).toContainText('revoked');
    await adminPage.getByTestId('danger-modal-confirm').click();
    await expect(alice.getByTestId('row-suspended')).toBeVisible();
    expect(suspended).toEqual(['u-1']);
  });
});
