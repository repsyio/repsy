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
 * The Proxies section of a Maven repo's `/:repo/settings` (RPS-2977): the upstreams a proxy repository reads missing
 * files from, and the switch, size and clear button of its cache.
 */
import { expect, type Locator, type Page } from '@playwright/test';

/** One `app-toggle` of the section; the drawn switch covers the checkbox, so the label is clicked. */
export class ProxyToggle {
  readonly input: Locator;
  private readonly label: Locator;

  constructor(root: Locator) {
    this.input = root.getByTestId('toggle-input');
    this.label = root.getByTestId('toggle-label');
  }

  async flip(): Promise<void> {
    await this.label.click();
  }
}

export class ProxiesSection {
  readonly root: Locator;
  readonly proxyToggle: ProxyToggle;
  readonly cacheToggle: ProxyToggle;
  readonly urlInput: Locator;
  readonly submitButton: Locator;
  readonly rows: Locator;
  readonly cacheFiles: Locator;
  readonly browseCacheLink: Locator;
  readonly clearCacheButton: Locator;

  constructor(page: Page) {
    this.root = page.getByTestId('settings-proxies');
    this.proxyToggle = new ProxyToggle(this.root.getByTestId('proxy-toggle'));
    this.cacheToggle = new ProxyToggle(this.root.getByTestId('proxy-cache-toggle'));
    this.urlInput = this.root.getByLabel('Proxy URL');
    this.submitButton = this.root.getByTestId('proxy-submit');
    this.rows = this.root.getByTestId('proxy-row');
    this.cacheFiles = this.root.getByTestId('proxy-cache-files');
    this.browseCacheLink = this.root.getByTestId('proxy-cache-browse');
    this.clearCacheButton = this.root.getByTestId('proxy-cache-clear');
  }

  async addUpstream(url: string): Promise<void> {
    await this.urlInput.fill(url);
    await this.submitButton.click();
    await expect(this.row(url)).toBeVisible();
  }

  row(url: string): Locator {
    return this.rows.filter({ hasText: url });
  }

  deleteButton(url: string): Locator {
    return this.row(url).getByTestId('proxy-delete');
  }
}
