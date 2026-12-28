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
 * REPO-01..03: the create-repository modal, opened from the repository list. Every repository the
 * UI creates is named with `seeder.reserveRepoName()` and adopted BEFORE the submit, so a failure
 * half way still deletes it.
 */
import { RepoType } from '../../../src/api/panel-api.js';
import { DESCRIPTION_MAX_TEXT, bulleted } from '../../../src/ui/credential-messages.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import { DashboardPage } from '../../../src/ui/pages/dashboard.js';
import { RepositoriesPage } from '../../../src/ui/pages/repositories.js';
import {
  CREATE_MODAL_DEFAULT_TYPE,
  UI_REPO_TYPES,
  uiRepoType,
} from '../../../src/ui/repo-types.js';

test.describe('Create repository modal', () => {
  // REPO-01: one generated case per type; a new protocol only needs a row in UI_REPO_TYPES.
  for (const repoType of UI_REPO_TYPES) {
    test(
      `REPO-01 (${repoType.slug}): admin creates a ${repoType.label} repository`,
      {
        tag: [
          ...(repoType.smoke ? ['@smoke'] : []),
          // One type on a pull request: the panel's create flow is the same code for all of them.
          ...(repoType.type === RepoType.MAVEN ? ['@pr'] : []),
        ],
      },
      async ({ adminPage, seeder, panelApi }) => {
        const repos = new RepositoriesPage(adminPage);
        const name = seeder.reserveRepoName(repoType.type);
        seeder.adoptRepo(name);
        await repos.goto();

        const modal = await repos.openCreateModal();
        await modal.selectType(repoType);
        await modal.fillName(name);
        // Creating reloads the list (one request); the success toast lives 3 s, so it is asserted
        // straight after.
        await repos.afterListResponse(() => modal.submitButton.click(), { page: 0 });

        await repos.toasts.expectSuccess('Repository created successfully');
        await modal.expectClosed();
        await repos.search(name);
        await expect(repos.row(name)).toBeVisible();
        await expect(repos.visibility(name)).toHaveText('Private');
        // The cell holds the whole name (CSS clips it when it does not fit).
        await expect(repos.list.inRow(name, 'row-name')).toHaveText(name);
        await expect(repos.list.inRow(name, 'row-created')).toContainText('ago');
        await expect(repos.list.inRow(name, 'row-size')).toHaveText('0 B');
        const created = (await panelApi.listAllRepos({ type: repoType.type, q: name })).find(
          (repo) => repo.name === name,
        );
        expect(created?.privateRepo).toBe(true);
      },
    );
  }

  test('REPO-01: a public repository with a description is created public', async ({
    adminPage,
    seeder,
    panelApi,
  }) => {
    const repos = new RepositoriesPage(adminPage);
    const npm = uiRepoType(RepoType.NPM);
    const name = seeder.reserveRepoName(npm.type);
    seeder.adoptRepo(name);
    await repos.goto();

    const modal = await repos.openCreateModal();
    await expect(modal.visibilityLabel).toHaveText('Private');
    await expect(modal.visibilityToggle).not.toBeChecked();
    await modal.create({
      type: npm,
      name,
      description: 'Created by the UI e2e suite',
      isPrivate: false,
    });

    await repos.toasts.expectSuccess('Repository created successfully');
    await modal.expectClosed();
    await expect(async () => {
      expect((await panelApi.getSettings(name)).privateRepo).toBe(false);
    }).toPass();
    await repos.search(name);
    await expect(repos.visibility(name)).toHaveText('Public');
  });

  test("REPO-01: the modal defaults to Docker, or to the list's type filter", async ({
    adminPage,
  }) => {
    const repos = new RepositoriesPage(adminPage);
    const cargo = uiRepoType(RepoType.CARGO);
    await repos.goto();

    const modal = await repos.openCreateModal();
    await expect(modal.typeToggle).toHaveText(CREATE_MODAL_DEFAULT_TYPE.label);
    await modal.closeButton.click();
    await modal.expectClosed();

    await repos.selectType(cargo);
    await repos.openCreateModal();
    await expect(modal.typeToggle).toHaveText(cargo.label);
  });

  // RPS-1267: Cancel sits inside the form; it must be a plain button, and Enter in the name field
  // must send exactly one create request (the form's own submit, not a second key handler).
  test('REPO-01: Cancel closes the modal without a create request, Enter in the name creates once', async ({
    adminPage,
    seeder,
  }) => {
    const repos = new RepositoriesPage(adminPage);
    const maven = uiRepoType(RepoType.MAVEN);
    const name = seeder.reserveRepoName(maven.type);
    seeder.adoptRepo(name);
    const creates: Array<{ url: string; body: unknown }> = [];
    adminPage.on('request', (request) => {
      // `POST /api/repos`: the type travels in the body (RPS-1268), not in the path.
      if (request.method() === 'POST' && /\/api\/repos$/.test(request.url())) {
        creates.push({ url: request.url(), body: request.postDataJSON() });
      }
    });
    await repos.goto();

    const modal = await repos.openCreateModal();
    await expect(modal.cancelButton).toHaveAttribute('type', 'button');
    await modal.fillName(name);
    await modal.cancelButton.click();
    await modal.expectClosed();
    // Give a stray submit the time it would need, then check nothing was sent.
    await new Promise((resolve) => setTimeout(resolve, 500));
    expect(creates).toEqual([]);

    await repos.openCreateModal();
    await expect(modal.nameInput).toHaveValue('');
    await modal.selectType(maven);
    await modal.fillName(name);
    await repos.afterListResponse(() => modal.nameInput.press('Enter'), { page: 0 });
    await repos.toasts.expectSuccess('Repository created successfully');
    await modal.expectClosed();
    expect(creates).toHaveLength(1);
    expect(creates[0].body).toMatchObject({ name, type: 'MAVEN', privateRepo: true });
  });

  test('REPO-01: creating from the dashboard works too and lands on the list', async ({
    adminPage,
    seeder,
  }) => {
    const dashboard = new DashboardPage(adminPage);
    const repos = new RepositoriesPage(adminPage);
    const maven = uiRepoType(RepoType.MAVEN);
    const name = seeder.reserveRepoName(maven.type);
    seeder.adoptRepo(name);
    await dashboard.open();

    const modal = await dashboard.openCreateModal();
    await modal.selectType(maven);
    await modal.fillName(name);
    await repos.afterListResponse(() => modal.submitButton.click(), { page: 0 });

    await repos.toasts.expectSuccess('Repository created successfully');
    await expect(adminPage).toHaveURL('/repositories');
    await repos.search(name);
    await expect(repos.row(name)).toBeVisible();
  });

  test.describe('REPO-02: validation', () => {
    const invalidNames: Array<[string, string, 'maxlength' | 'pattern']> = [
      ['a name of 26 characters', 'a'.repeat(26), 'maxlength'],
      ['a leading dash', '-repo', 'pattern'],
      ['a space', 'my repo', 'pattern'],
      ['a dot', 'my.repo', 'pattern'],
      ['a slash', 'my/repo', 'pattern'],
      ['a non-ASCII letter', 'répo', 'pattern'],
    ];

    test('the empty name shows "required" and disables Create', async ({ adminPage }) => {
      const repos = new RepositoriesPage(adminPage);
      await repos.goto();
      const modal = await repos.openCreateModal();

      // The message only shows once the field was touched and left.
      await expect(modal.submitButton).toBeDisabled();
      await modal.fillName('x');
      await expect(modal.anyError()).toHaveCount(0);
      await modal.fillName('');

      await expect(modal.nameError('required')).toBeVisible();
      await expect(modal.nameError('required')).toContainText('Should not be empty');
      await expect(modal.submitButton).toBeDisabled();
    });

    for (const [title, value, validator] of invalidNames) {
      test(`${title} shows "${validator}" and disables Create`, async ({ adminPage }) => {
        const repos = new RepositoriesPage(adminPage);
        await repos.goto();
        const modal = await repos.openCreateModal();

        await modal.fillName(value);

        await expect(modal.nameError(validator)).toBeVisible();
        await expect(modal.anyError()).toHaveCount(1);
        await expect(modal.submitButton).toBeDisabled();
      });
    }

    test('25 characters, an underscore start and a dash inside are accepted', async ({
      adminPage,
    }) => {
      const repos = new RepositoriesPage(adminPage);
      await repos.goto();
      const modal = await repos.openCreateModal();

      await modal.fillName('_' + 'a-Z_9'.repeat(4) + '1234');
      await expect(modal.nameInput).toHaveValue(/^.{25}$/);
      await expect(modal.anyError()).toHaveCount(0);
      await expect(modal.submitButton).toBeEnabled();
    });

    test('a name reserved for the panel is refused', async ({ adminPage }) => {
      const repos = new RepositoriesPage(adminPage);
      await repos.goto();
      const modal = await repos.openCreateModal();

      await modal.fillName('login');

      await expect(modal.reservedNameError()).toBeVisible();
      await expect(modal.submitButton).toBeDisabled();
    });

    test('a description of exactly 500 characters is accepted', async ({ adminPage }) => {
      const repos = new RepositoriesPage(adminPage);
      await repos.goto();
      const modal = await repos.openCreateModal();

      await modal.fillName('valid_name');
      await modal.fillDescription('d'.repeat(500));

      await expect(modal.descriptionError()).toHaveCount(0);
      await expect(modal.submitButton).toBeEnabled();
    });

    test('a description over 500 characters shows "maxlength" and disables Create', async ({
      adminPage,
    }) => {
      const repos = new RepositoriesPage(adminPage);
      await repos.goto();
      const modal = await repos.openCreateModal();

      await modal.fillName('valid_name');
      // The textarea has no maxlength attribute (RPS-1265): the validator and the counter are the limit,
      // so the browser never cuts typed or pasted text and the message can show.
      await expect(modal.descriptionInput).not.toHaveAttribute('maxlength', /.*/);
      await expect(modal.descriptionCounter()).toHaveText('0/500');
      // Real key presses (what a user types), not fill(). 501 of them outlast the 10 s action timeout on a
      // loaded runner (the h2-ui leg of RPS-2987's nightly), so this one action gets more time.
      await modal.descriptionInput.click();
      await modal.descriptionInput.pressSequentially('d'.repeat(501), { timeout: 60_000 });
      await modal.descriptionInput.blur();

      await expect(modal.descriptionInput).toHaveValue('d'.repeat(501));
      await expect(modal.descriptionCounter()).toHaveText('501/500');
      await expect(modal.descriptionError()).toHaveText(bulleted(DESCRIPTION_MAX_TEXT));
      await expect(modal.submitButton).toBeDisabled();

      // Pasted text keeps its whole length as well, and cutting it back to 500 clears the message.
      await modal.descriptionInput.fill('p'.repeat(600));
      await expect(modal.descriptionInput).toHaveValue('p'.repeat(600));
      await expect(modal.descriptionCounter()).toHaveText('600/500');
      await modal.descriptionInput.fill('d'.repeat(500));
      await expect(modal.descriptionCounter()).toHaveText('500/500');
      await expect(modal.descriptionError()).toHaveCount(0);
      await expect(modal.submitButton).toBeEnabled();
    });
  });

  test('REPO-03: a duplicate name shows the server error and keeps the modal open', async ({
    adminPage,
    seeder,
    panelApi,
    pageErrors,
  }) => {
    pageErrors.allowToast(
      'The repository exists. Please try another name.',
      'by design: a duplicate name is refused',
    );
    const repos = new RepositoriesPage(adminPage);
    const maven = uiRepoType(RepoType.MAVEN);
    const existing = await seeder.createRepo(RepoType.MAVEN);
    await repos.goto();

    const modal = await repos.openCreateModal();
    await modal.selectType(maven);
    await modal.fillName(existing.name);
    await modal.submitButton.click();

    await repos.toasts.expectError('The repository exists. Please try another name.');
    await expect(repos.toasts.success()).toHaveCount(0);
    await modal.expectOpen();
    await expect(modal.nameInput).toHaveValue(existing.name);
    // The form is usable again (it is disabled while the request runs).
    await expect(modal.submitButton).toBeEnabled();
    const same = (await panelApi.listAllRepos({ type: RepoType.MAVEN })).filter(
      (repo) => repo.name === existing.name,
    );
    expect(same).toHaveLength(1);
  });
});
