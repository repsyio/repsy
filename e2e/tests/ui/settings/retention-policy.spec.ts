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
 * SET-17, the Retention Policy section of `/:repo/settings` (RPS-2803): enabling it, previewing unsaved rules,
 * saving them, asking for a run and reading the run with the versions it deleted, on an npm repo with seeded
 * versions. What the run deleted is read back through the panel API. The e2e stack runs the scheduler every 5
 * seconds (`RETENTION_INTERVAL` in docker-compose.stack.yml). Repsy Cloud has no retention yet (RPS-2804/2805).
 */
import { callOperation } from '../../../src/api/contract-checks.js';
import { RepoType } from '../../../src/api/panel-api.js';
import { seedPackage } from '../../../src/seed/packages.js';
import { expect, test } from '../../../src/ui/package-fixtures.js';
import { RepoSettingsPage } from '../../../src/ui/pages/repo-settings/page.js';

const RUN_TIMEOUT_MS = 90_000;

test.describe(
  'Repository settings: retention policy',
  { tag: ['@settings', '@cloud-skip'] },
  () => {
    test(
      'SET-17 enable, preview, save and run a retention policy, then read the run',
      { tag: '@smoke' },
      async ({ adminPage, seeder }) => {
        const repo = await seeder.createRepo(RepoType.NPM);
        const packageName = `e2e-${seeder.runId}-ui-retained`;
        for (const version of ['1.0.0', '1.0.1', '1.0.2', '1.0.3']) {
          await seedPackage(repo, seeder, { name: packageName, version, scoped: false });
        }
        const settings = new RepoSettingsPage(adminPage, repo.name);
        const section = settings.retentionPolicy;
        await settings.goto();

        await expect(section.root).toBeVisible();
        await section.expectEnabled(false);
        await expect(section.status).toHaveText('Retention does not run');
        await expect(section.formatHint).toContainText('dist-tag');
        await expect(section.noRuns).toBeVisible();

        await section.flip();
        await settings.shell.toasts.expectSuccess('Retention policy enabled.');
        await section.expectEnabled(true);

        // Keep only the newest version, whatever its age: the three older ones go.
        await section.edit();
        await section.keepLastN.selectOption({ label: '1 version' });
        await section.keepDays.selectOption({ label: 'Any age' });
        await section.previewButton.click();
        await expect(section.preview).toContainText('would delete 3 versions');
        await expect(section.previewItems).toHaveCount(3);

        await section.saveButton.click();
        await settings.shell.toasts.expectSuccess('Retention policy saved successfully!');
        await expect(section.status).toContainText('keeps the newest 1 version of every package');

        await section.runButton.click();
        await settings.shell.toasts.expectSuccess('The retention policy runs within a minute.');
        // A scheduled run may come first (the policy is due as soon as it is enabled): wait for the manual one.
        const manualRun = section.runs.filter({ hasText: 'manual' }).first();
        await expect
          .poll(
            async () => {
              await section.refreshRuns.click();
              return manualRun
                .getByTestId('retention-policy-run-status')
                .textContent({ timeout: 1_000 })
                .catch(() => null);
            },
            { timeout: RUN_TIMEOUT_MS, message: 'the manual run appears and finishes' },
          )
          .toBe('SUCCEEDED');
        await expect(manualRun).toContainText('3 deleted');

        await manualRun.getByRole('button').first().click();
        await expect(section.runVersions).toHaveCount(3);

        const remaining = await callOperation(
          'listNpmPackageVersions',
          { repoName: repo.name, packageName },
          { query: 'size=100' },
        );
        expect(remaining.status).toBe(200);
        expect(
          (remaining.json as { content: { version: string }[] }).content.map((v) => v.version),
        ).toEqual(['1.0.3']);
      },
    );

    test('SET-17 a Docker repo has its cleanup policy and no retention policy', async ({
      adminPage,
      seeder,
    }) => {
      const repo = await seeder.createRepo(RepoType.DOCKER);
      const settings = new RepoSettingsPage(adminPage, repo.name);
      await settings.goto();

      await expect(settings.root).toBeVisible();
      await expect(adminPage.getByTestId('settings-cleanup-policy')).toBeVisible();
      await expect(settings.retentionPolicy.root).toHaveCount(0);
    });
  },
);
