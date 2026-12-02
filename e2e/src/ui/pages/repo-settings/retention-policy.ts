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
 * The Retention Policy section of `/:repo/settings` (RPS-2799, RPS-2803), on every repo type but Docker: an
 * enable switch, Edit opens the rules form (cadence, keep the most recent, older than, package and keep patterns,
 * prereleases only), Preview lists what the unsaved rules would delete, Save stores them, Run now asks for a run,
 * and Recent runs lists the runs with the versions each one deleted.
 */
import { expect, type Locator, type Page } from '@playwright/test';

export class RetentionPolicySection {
  readonly root: Locator;
  /** The `role="switch"` checkbox of the enable toggle. */
  readonly toggleInput: Locator;
  /** The text next to the switch (`Enabled`/`Disabled`); clicking it flips the switch. */
  readonly toggleLabel: Locator;
  readonly status: Locator;
  readonly formatHint: Locator;
  readonly editButton: Locator;
  readonly runButton: Locator;
  readonly keepLastN: Locator;
  readonly keepDays: Locator;
  readonly packageRegex: Locator;
  readonly keepRegex: Locator;
  readonly prereleaseOnly: Locator;
  readonly previewButton: Locator;
  readonly preview: Locator;
  readonly previewItems: Locator;
  readonly saveButton: Locator;
  readonly refreshRuns: Locator;
  readonly noRuns: Locator;
  readonly runs: Locator;
  readonly runVersions: Locator;

  constructor(page: Page) {
    this.root = page.getByTestId('settings-retention-policy');
    const toggle = this.root.getByTestId('retention-policy-toggle');
    this.toggleInput = toggle.getByTestId('toggle-input');
    this.toggleLabel = toggle.getByTestId('toggle-label');
    this.status = this.root.getByTestId('retention-policy-status');
    this.formatHint = this.root.getByTestId('retention-policy-format-hint');
    this.editButton = this.root.getByTestId('retention-policy-edit');
    this.runButton = this.root.getByTestId('retention-policy-run');
    this.keepLastN = this.root.locator('#retentionKeepLastN');
    this.keepDays = this.root.locator('#retentionKeepDays');
    this.packageRegex = this.root.getByTestId('retention-policy-package-regex');
    this.keepRegex = this.root.getByTestId('retention-policy-keep-regex');
    this.prereleaseOnly = this.root.getByTestId('retention-policy-prerelease-only');
    this.previewButton = this.root.getByTestId('retention-policy-preview-button');
    this.preview = this.root.getByTestId('retention-policy-preview');
    this.previewItems = this.root.getByTestId('retention-policy-preview-item');
    this.saveButton = this.root.getByTestId('retention-policy-save');
    this.refreshRuns = this.root.getByTestId('retention-policy-refresh-runs');
    this.noRuns = this.root.getByTestId('retention-policy-no-runs');
    this.runs = this.root.getByTestId('retention-policy-run-item');
    this.runVersions = this.root.getByTestId('retention-policy-run-version');
  }

  /** Flips the enable switch; the PATCH is on its way when this returns. */
  async flip(): Promise<void> {
    await this.toggleLabel.click();
  }

  async expectEnabled(enabled: boolean): Promise<void> {
    if (enabled) {
      await expect(this.toggleInput).toBeChecked();
    } else {
      await expect(this.toggleInput).not.toBeChecked();
    }
  }

  /** Opens the rules form. */
  async edit(): Promise<void> {
    await this.editButton.click();
    await expect(this.saveButton).toBeVisible();
  }
}
