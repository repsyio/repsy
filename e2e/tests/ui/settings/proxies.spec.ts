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
 * SET-18, the Proxies section of a Maven repo's `/:repo/settings` (RPS-2977). The upstream of the proxy repository is
 * a second repository of the same instance, so a real file travels the whole way without the internet: the stack
 * allows its own address with `PROXY_ALLOWED_HOSTS=localhost`.
 */
import { RepoType } from '../../../src/api/panel-api.js';
import { repoPath, repoUrl } from '../../../src/repo-url.js';
import { target } from '../../../src/target.js';
import { expect, test } from '../../../src/ui/package-fixtures.js';
import { RepoSettingsPage } from '../../../src/ui/pages/repo-settings/page.js';

/** Where Repsy reaches itself, inside its container, whatever host port the stack is published on. */
const upstreamUrl = (repoName: string) => `http://localhost:9090/${repoPath(repoName)}`;

test.describe('Repository settings: proxies', { tag: '@settings' }, () => {
  test('SET-18 a file of the upstream is served, cached, browsed and cleared', async ({
    adminPage,
    seeder,
    seedPackage,
  }) => {
    test.skip(target.isRemote, 'the instance has to allow its own address as an upstream');

    const upstream = await seeder.createRepo(RepoType.MAVEN, { privateRepo: false });
    const published = await seedPackage(upstream);
    const [group, artifact] = published.name.split(':');
    const folder = `${group.replaceAll('.', '/')}/${artifact}/${published.version}`;
    const pom = `${folder}/${artifact}-${published.version}.pom`;
    const proxy = await seeder.createRepo(RepoType.MAVEN, { privateRepo: false });

    const settings = new RepoSettingsPage(adminPage, proxy.name);
    const section = settings.proxies;
    await settings.goto();
    await expect(section.cacheToggle.input).toBeDisabled();
    await section.proxyToggle.flip();
    await expect(section.proxyToggle.input).toBeChecked();
    await expect(section.cacheToggle.input).toBeEnabled();
    await section.cacheToggle.flip();
    await expect(section.cacheFiles).toHaveText('0');
    await section.addUpstream(upstreamUrl(upstream.name));

    const original = await fetch(repoUrl(upstream.name, pom));
    const proxied = await fetch(repoUrl(proxy.name, pom));
    expect(proxied.status).toBe(200);
    expect(await proxied.text()).toBe(await original.text());
    expect((await fetch(repoUrl(proxy.name, `${folder}/nobody-has-this.jar`))).status).toBe(404);

    await settings.reload();
    await expect(section.proxyToggle.input).toBeChecked();
    await expect(section.rows).toHaveCount(1);
    await expect(section.cacheFiles).toHaveText('1');

    await section.browseCacheLink.click();
    await expect(adminPage).toHaveURL(new RegExp(`/${proxy.name}/settings/cache$`));
    await adminPage.getByTestId('row-open').first().click();
    await expect(adminPage.getByTestId('cache-browser-breadcrumb-dir')).toHaveCount(1);

    await settings.goto();
    await section.clearCacheButton.click();
    await settings.shell.dangerModal.confirm();
    await settings.shell.toasts.expectSuccess('The cache is being cleared');
    await expect(section.cacheFiles).toHaveText('0');
  });

  test('SET-18 an upstream on a private address is refused, and one is removed after a confirmation', async ({
    adminPage,
    seeder,
    pageErrors,
  }) => {
    test.skip(target.isRemote, 'the instance has to allow its own address as an upstream');

    pageErrors.allow(
      /The URL points at an address/,
      'the panel logs the refusal this test provokes',
    );
    const repo = await seeder.createRepo(RepoType.MAVEN);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    const section = settings.proxies;
    await settings.goto();
    await expect(section.urlInput).toBeDisabled();
    await section.proxyToggle.flip();
    await expect(section.urlInput).toBeEnabled();

    await section.urlInput.fill('http://169.254.169.254/latest');
    await section.submitButton.click();
    await expect(settings.shell.toasts.error(/not allowed/)).toBeVisible();
    await expect(section.rows).toHaveCount(0);

    const url = upstreamUrl('another-repo');
    await section.addUpstream(url);
    await section.deleteButton(url).click();
    await settings.shell.dangerModal.expectOpen('Delete Proxy URL');
    await settings.shell.dangerModal.confirm();
    await expect(section.rows).toHaveCount(0);
  });

  test('SET-18 only a Maven repo has the Proxies section', async ({ adminPage, seeder }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const settings = new RepoSettingsPage(adminPage, repo.name);
    await settings.goto();

    await expect(settings.versionPolicy.root).toBeVisible();
    await expect(settings.proxies.root).toHaveCount(0);
  });
});
