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
 * SET-15, the Version Policy section of `/:repo/settings` (RPS-2785): where it sits, the selector (Any and SemVer
 * save at once), the CalVer pattern field (an invalid format is shown as an error and never sent), the CalVer
 * presets, and the exempt tags of a Docker repo. Every change is read back through the panel API and again after a
 * reload, so the test proves what the server stores, not what the control shows.
 */
import type { Page, Request } from '@playwright/test';

import { RepoType, VersionPolicy } from '../../../src/api/panel-backend.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import { RepoSettingsPage } from '../../../src/ui/pages/repo-settings/page.js';
import { VERSION_POLICY_OPTIONS } from '../../../src/ui/pages/repo-settings/version-policy.js';
import { setVersionPolicy } from '../../../src/seed/version-policy.js';

const SAVED = 'Version policy saved';
const SEMVER_HINT = /Only Semantic Versioning versions can be uploaded/;
const ANY_HINT = /Any version name can be uploaded/;

/** Counts the settings PUTs the page sends from now on. */
function countSettingsPuts(page: Page): () => number {
  let count = 0;
  page.on('request', (request: Request) => {
    if (request.method() === 'PUT' && new URL(request.url()).pathname.endsWith('/settings')) {
      count += 1;
    }
  });
  return () => count;
}

test.describe('Repository settings: version policy', { tag: '@settings' }, () => {
  test('SET-15 the Version Policy section sits right after Package Override', async ({
    adminPage,
    seeder,
  }) => {
    for (const type of [RepoType.MAVEN, RepoType.DOCKER]) {
      const repo = await seeder.createRepo(type);
      const settings = new RepoSettingsPage(adminPage, repo.name);
      await settings.goto();
      await expect(settings.versionPolicy.root).toBeVisible();

      const order = await settings.sectionOrder();
      expect(
        order[order.indexOf('settings-override') + 1],
        `${type}: the section after Package Override`,
      ).toBe('settings-version-policy');
    }
  });

  test('SET-15 choosing SemVer saves it at once and a reload shows SemVer with its hint', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.versionPolicy;
    await settings.goto();

    await expect(section.toggle).toHaveText('Any');
    await expect(section.hint).toContainText(ANY_HINT);
    // Only a Docker repo has exempt tags, and only CalVer and Regex a pattern.
    await expect(section.exemptTagInput).toHaveCount(0);
    await expect(section.pattern).toHaveCount(0);

    await section.choose(VERSION_POLICY_OPTIONS.SEMVER);
    await settings.shell.toasts.expectSuccess(SAVED);
    await expect
      .poll(async () => (await panelApi.getSettings(repo.name)).versionPolicy)
      .toBe(VersionPolicy.SEMVER);
    await expect(section.toggle).toHaveText('SemVer');
    await expect(section.hint).toContainText(SEMVER_HINT);

    await settings.reload();
    await expect(section.toggle).toHaveText('SemVer');
    await expect(section.hint).toContainText(SEMVER_HINT);
    await expect(section.pattern).toHaveCount(0);

    await section.choose(VERSION_POLICY_OPTIONS.NONE);
    await settings.shell.toasts.expectSuccess(SAVED);
    await expect
      .poll(async () => (await panelApi.getSettings(repo.name)).versionPolicy)
      .toBe(VersionPolicy.NONE);
    await expect(section.hint).toContainText(ANY_HINT);
  });

  test('SET-15 an invalid CalVer format shows an error and is not saved', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.MAVEN);
    await setVersionPolicy(seeder, repo.name, { policy: VersionPolicy.SEMVER });
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.versionPolicy;
    await settings.goto();
    await expect(section.toggle).toHaveText('SemVer');
    const puts = countSettingsPuts(adminPage);

    // CalVer needs a format first: choosing it alone sends nothing.
    await section.choose(VERSION_POLICY_OPTIONS.CALVER);
    await expect(section.pattern).toBeVisible();
    await expect(section.pattern).toHaveValue('');

    await section.submitPattern('YYYY.NOPE');
    await expect(section.patternError).toHaveText('"NOPE" is not a CalVer token or separator');
    await expect(section.patternValid).toHaveCount(0);
    await section.pattern.blur();
    await expect(section.patternError).toBeVisible();

    expect(puts(), 'no settings PUT for an invalid format').toBe(0);
    expect(await panelApi.getSettings(repo.name)).toMatchObject({
      versionPolicy: VersionPolicy.SEMVER,
    });

    await settings.reload();
    await expect(section.toggle).toHaveText('SemVer');
    await expect(section.hint).toContainText(SEMVER_HINT);
    await expect(section.pattern).toHaveCount(0);
  });

  test('SET-15 a CalVer preset saves its format and the page shows it as valid with an example', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.PYPI);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.versionPolicy;
    await settings.goto();

    await section.choose(VERSION_POLICY_OPTIONS.CALVER);
    await section.preset('YYYY.0M.MICRO').click();
    await settings.shell.toasts.expectSuccess(SAVED);
    await expect
      .poll(async () => {
        const stored = await panelApi.getSettings(repo.name);
        return { policy: stored.versionPolicy, pattern: stored.versionPattern };
      })
      .toEqual({ policy: VersionPolicy.CALVER, pattern: 'YYYY.0M.MICRO' });
    await expect(section.pattern).toHaveValue('YYYY.0M.MICRO');
    await expect(section.patternValid).toBeVisible();
    await expect(section.example).toContainText(String(new Date().getFullYear()));

    await settings.reload();
    await expect(section.toggle).toHaveText('CalVer');
    await expect(section.hint).toContainText(
      /Only versions in the CalVer format below can be uploaded/,
    );
    await expect(section.pattern).toHaveValue('YYYY.0M.MICRO');
    await expect(section.patternValid).toBeVisible();
  });

  test('SET-15 Docker exempt tags are added with Enter and a comma, removed with their button, and persist', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.DOCKER);
    await setVersionPolicy(seeder, repo.name, { policy: VersionPolicy.SEMVER });
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.versionPolicy;
    const storedTags = async () => (await panelApi.getSettings(repo.name)).versionPolicyExemptTags;
    await settings.goto();
    await section.expectExemptTags([]);

    await section.addExemptTag('latest');
    await settings.shell.toasts.expectSuccess(SAVED);
    await expect.poll(storedTags).toEqual(['latest']);

    await section.exemptTagInput.fill('stable');
    await section.exemptTagInput.press(',');
    await expect.poll(storedTags).toEqual(['latest', 'stable']);
    await section.expectExemptTags(['latest', 'stable']);

    await settings.reload();
    await section.expectExemptTags(['latest', 'stable']);

    await section.removeButton('latest').click();
    await expect.poll(storedTags).toEqual(['stable']);
    await section.expectExemptTags(['stable']);

    await settings.reload();
    await section.expectExemptTags(['stable']);
    // The tags are saved on their own: the policy is untouched.
    expect((await panelApi.getSettings(repo.name)).versionPolicy).toBe(VersionPolicy.SEMVER);
  });
});
