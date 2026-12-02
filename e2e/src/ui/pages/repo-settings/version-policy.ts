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
 * The Version Policy section of `/:repo/settings` (RPS-2785): a selector (Any, SemVer, CalVer, Regex) that saves Any
 * and SemVer at once, a pattern field for CalVer and Regex that saves a valid pattern on Enter or blur (an invalid
 * one shows an error and sends nothing), the CalVer presets that save the format they name, and, on a Docker repo,
 * the exempt tags as chips with an input (Enter or a comma adds, the chip's "Remove <tag>" button removes; each
 * change saves). Every save raises the toast "Version policy saved".
 */
import { expect, type Locator, type Page } from '@playwright/test';

/** The labels of the selector's options; `selector-option-<label>` carries them as written here. */
export const VERSION_POLICY_OPTIONS = {
  NONE: 'any',
  SEMVER: 'SemVer',
  CALVER: 'CalVer',
  REGEX: 'regex',
} as const;
export type VersionPolicyOption =
  (typeof VERSION_POLICY_OPTIONS)[keyof typeof VERSION_POLICY_OPTIONS];

export class VersionPolicySection {
  readonly root: Locator;
  readonly selector: Locator;
  /** The selector button; it shows the chosen option capitalised (`Any`, `SemVer`, `CalVer`, `Regex`). */
  readonly toggle: Locator;
  readonly menu: Locator;
  readonly hint: Locator;
  readonly pattern: Locator;
  readonly patternError: Locator;
  readonly patternValid: Locator;
  readonly example: Locator;
  readonly exemptTags: Locator;
  readonly exemptTagInput: Locator;
  readonly tagError: Locator;

  constructor(page: Page) {
    this.root = page.getByTestId('settings-version-policy');
    this.selector = this.root.getByTestId('settings-version-policy-selector');
    this.toggle = this.selector.getByTestId('selector-toggle');
    this.menu = this.selector.getByTestId('selector-menu');
    this.hint = this.root.getByTestId('settings-version-policy-hint');
    this.pattern = this.root.getByTestId('settings-version-policy-pattern');
    this.patternError = this.root.getByTestId('settings-version-policy-error');
    this.patternValid = this.root.getByTestId('settings-version-policy-valid');
    this.example = this.root.getByTestId('settings-version-policy-example');
    this.exemptTags = this.root.getByTestId('settings-version-policy-exempt-tag');
    this.exemptTagInput = this.root.getByTestId('settings-version-policy-exempt-tags');
    this.tagError = this.root.getByTestId('settings-version-policy-tag-error');
  }

  option(label: VersionPolicyOption): Locator {
    return this.menu.getByTestId(`selector-option-${label}`);
  }

  preset(format: string): Locator {
    return this.root.getByTestId(`settings-version-policy-preset-${format}`);
  }

  /** Opens the menu and picks `label`. For Any and SemVer the PUT is on its way when this returns. */
  async choose(label: VersionPolicyOption): Promise<void> {
    await this.toggle.click();
    await expect(this.menu).toBeVisible();
    await this.option(label).click();
    await expect(this.menu).toBeHidden();
  }

  /** Types `pattern` into the empty pattern field without leaving it, so nothing is saved yet. */
  async typePattern(pattern: string): Promise<void> {
    await this.pattern.fill(pattern);
  }

  /** Types `pattern` and presses Enter, which saves it when it is valid. */
  async submitPattern(pattern: string): Promise<void> {
    await this.typePattern(pattern);
    await this.pattern.press('Enter');
  }

  /** Types `tag` into the exempt tags input and presses Enter (one save). */
  async addExemptTag(tag: string): Promise<void> {
    await this.exemptTagInput.fill(tag);
    await this.exemptTagInput.press('Enter');
  }

  /** The chip's own "Remove <tag>" button (one save). */
  removeButton(tag: string): Locator {
    return this.root.getByRole('button', { name: `Remove ${tag}`, exact: true });
  }

  /** The chips shown, in order. */
  async expectExemptTags(tags: readonly string[]): Promise<void> {
    await expect(this.exemptTags).toHaveCount(tags.length);
    if (tags.length > 0) {
      // A chip is the tag followed by its remove button's "×".
      await expect(this.exemptTags).toHaveText(
        tags.map((tag) => new RegExp(`^\\s*${tag}\\s*×\\s*$`)),
      );
    }
  }
}
