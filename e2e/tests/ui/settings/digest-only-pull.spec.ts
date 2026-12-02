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
 * SET-16, the Pull by Digest Only section of a Docker repo's `/:repo/settings` (RPS-2784): the toggle saves at once
 * and is read back through the panel API and after a reload, and with it on the tag page gives the pull command by
 * the manifest digest instead of the tag, since a pull by tag would be refused.
 */
import { RepoType } from '../../../src/api/panel-api.js';
import { env } from '../../../src/env.js';
import { repoPath } from '../../../src/repo-url.js';
import { expect, test } from '../../../src/ui/package-fixtures.js';
import { DESCRIPTORS, protocolPages } from '../../../src/ui/pages/protocol.js';
import { RepoSettingsPage } from '../../../src/ui/pages/repo-settings/page.js';

test.describe('Repository settings: pull by digest only', { tag: '@settings' }, () => {
  test('SET-16 the Pull by Digest Only toggle switches on and off and each state persists', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.DOCKER);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.digestOnlyPull;
    const stored = async () => (await panelApi.getSettings(repo.name)).digestOnlyPull;
    await settings.goto();

    await section.expectChecked(false);
    await expect(section.label).toHaveText('Off');
    await expect(section.hint).toHaveText('Images can be pulled by tag or by digest.');

    await section.flip();
    await settings.shell.toasts.expectSuccess('Images can now be pulled by digest only');
    await section.expectChecked(true);
    await expect(section.hint).toHaveText('Pulls by tag are refused.');
    await expect.poll(stored).toBe(true);
    await settings.reload();
    await section.expectChecked(true);
    await expect(section.label).toHaveText('On');

    await section.flip();
    await settings.shell.toasts.expectSuccess('Images can be pulled by tag again');
    await section.expectChecked(false);
    await expect.poll(stored).toBe(false);
    await settings.reload();
    await section.expectChecked(false);
  });

  test('SET-16 only a Docker repo has the Pull by Digest Only section', async ({
    adminPage,
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    await settings.goto();

    await expect(settings.versionPolicy.root).toBeVisible();
    await expect(settings.digestOnlyPull.root).toHaveCount(0);
  });

  test('SET-16 with Pull by Digest Only on, the tag page pulls by the manifest digest', async ({
    adminPage,
    seeder,
    seedPackage,
  }) => {
    const repo = await seeder.createRepo(RepoType.DOCKER);
    const image = await seedPackage(repo);
    const digest = image.extra['digest'];
    expect(digest, 'the seeded manifest digest').toMatch(/^sha256:[0-9a-f]{64}$/);
    const reference = `${new URL(env.repoBaseUrl).host}/${repoPath(repo.name)}/${image.name}`;
    const tagPage = protocolPages(adminPage, DESCRIPTORS.docker, repo.name).detail(image);

    // Off: the tag page pulls by the tag.
    await tagPage.goto();
    await expect(tagPage.installText).toHaveText(`docker pull ${reference}:${image.version}`);

    await seeder.setSettings(repo.name, { digestOnlyPull: true });
    await tagPage.goto();
    await expect(tagPage.installText).toHaveText(`docker pull ${reference}@${digest}`);
  });
});
