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
 * RPS-2849: the admin audit log page (`/audit-log`) and the audit log card of the repository settings.
 *
 * The real test creates and deletes a repository through the API and finds both events, signed by the
 * harness admin, by searching for the run's repository name (other tests write events on the same stack,
 * so nothing here assumes the unfiltered list). The empty and error states are stubbed on top of the real
 * stack with `page.route`.
 */
import { readFile } from 'node:fs/promises';

import { RepoType } from '../../../src/api/panel-api.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import { type PagedModelAuditEventItem } from '../../../src/ui/stub-models.js';
import { fulfillJson, fulfillText } from '../../../src/ui/stub-responses.js';

const MOCKED = '@mocked';
const AUDIT_LIST = /\/api\/audit-events(\?|$)/;

// @cloud-skip: the audit log is in Repsy OS first; Cloud takes it with RPS-2850.
test.describe('RPS-2849 audit log', { tag: ['@cloud-skip'] }, () => {
  test(
    'lists a repository create and delete by the admin, filters them and exports them',
    { tag: ['@smoke'] },
    async ({ adminPage, adminSession, seeder, panelApi }) => {
      const repo = await seeder.createRepo(RepoType.MAVEN);
      await panelApi.deleteRepo(repo.name);

      await adminPage.goto('/audit-log');
      await expect(adminPage.getByTestId('audit-log-title')).toBeVisible();
      await adminPage.getByTestId('audit-log-search').getByRole('textbox').fill(repo.name);

      const rows = adminPage.getByTestId('audit-log-row');
      const created = rows.filter({ hasText: `Created repository ${repo.name}` });
      const deleted = rows.filter({ hasText: `Deleted repository ${repo.name}` });
      await expect(created).toHaveCount(1);
      await expect(deleted).toHaveCount(1);
      await expect(created.getByTestId('row-actor')).toContainText(adminSession.username);
      await expect(created.getByTestId('row-outcome')).toHaveText('Success');

      // A row opens to its code and channel.
      await created.getByRole('button').click();
      await expect(created.getByTestId('row-details')).toContainText('repo.create');

      // The outcome filter leaves nothing: both events succeeded.
      const outcome = adminPage.getByTestId('audit-log-outcome-filter');
      await outcome.getByTestId('selector-toggle').click();
      await outcome.getByTestId('selector-option-Denied').click();
      await expect(adminPage.getByTestId('audit-log-empty')).toBeVisible();
      await outcome.getByTestId('selector-toggle').click();
      await outcome.getByTestId('selector-option-All outcomes').click();
      await expect(rows).toHaveCount(2);

      // The CSV export carries the same filter.
      const download = adminPage.waitForEvent('download');
      await adminPage.getByTestId('audit-log-export-csv').click();
      const file = await download;
      const csv = await readFile((await file.path()) ?? '', 'utf8');
      expect(csv).toContain('repo.create');
      expect(csv).toContain('repo.delete');
      expect(csv).toContain(repo.name);
    },
  );

  test('the repository settings card lists the events of that repository', async ({
    adminPage,
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.MAVEN);

    await adminPage.goto(`/${repo.name}/settings`);
    await adminPage.getByTestId('settings-audit-log-toggle').click();

    const card = adminPage.getByTestId('settings-audit-log');
    await expect(
      card.getByTestId('audit-log-row').filter({ hasText: 'Created repository' }),
    ).toHaveCount(1);
    await expect(card.getByTestId('row-repo')).toHaveCount(0);
  });

  test('says so when no event matches', { tag: [MOCKED] }, async ({ adminPage }) => {
    await adminPage.route(AUDIT_LIST, (route) =>
      fulfillJson<PagedModelAuditEventItem>(route, 200, {
        content: [],
        page: { size: 10, number: 0, totalElements: 0, totalPages: 0 },
      }),
    );

    await adminPage.goto('/audit-log');

    await expect(adminPage.getByTestId('audit-log-empty')).toContainText(
      'No events match these filters',
    );
  });

  test('shows the error state and recovers on retry', { tag: [MOCKED] }, async ({ adminPage }) => {
    let failing = true;
    await adminPage.route(AUDIT_LIST, (route) =>
      failing ? fulfillText(route, 500, 'stubbed failure') : route.continue(),
    );

    await adminPage.goto('/audit-log');
    await expect(adminPage.getByTestId('audit-log-error')).toContainText(
      "Couldn't load the audit log",
    );

    failing = false;
    await adminPage.getByTestId('audit-log-retry').click();
    await expect(adminPage.getByTestId('audit-log-error')).toHaveCount(0);
  });
});
