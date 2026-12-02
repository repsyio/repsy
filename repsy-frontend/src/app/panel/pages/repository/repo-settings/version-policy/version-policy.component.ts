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

import { Component, EventEmitter, Input, OnInit, Output, ViewChild } from '@angular/core';
import { FormGroup, FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

import { ReposApi, RepoSettingsForm, VersionPolicy } from '../../../../../../generated/api';
import { SelectorComponent } from '../../../../shared/components/selector/selector.component';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { RepoType } from '../../../../shared/dtos/repo/repo-type';
import { saveRepoSetting } from '../save-repo-setting';
import { checkPattern, isDockerTag, PatternCheck } from './version-pattern';

/** The calver.org formats offered as one-click presets (RPS-2785); any other token format can be typed. */
export const CALVER_PRESETS = ['YYYY.0M.0D', 'YYYY.0M.MICRO', 'YY.0M.MICRO'];

/** What the selector shows for each policy, in the order it lists them. */
export const POLICY_LABELS: Record<VersionPolicy, string> = {
  [VersionPolicy.None]: 'any',
  [VersionPolicy.Semver]: 'SemVer',
  [VersionPolicy.Calver]: 'CalVer',
  [VersionPolicy.Regex]: 'regex',
};

/**
 * Which version names an upload of a new version may use (RPS-2785), as labelled form rows. The selector saves Any
 * and SemVer at once; CalVer and Regex save their pattern on Enter, when the field is left or with a preset, once it
 * passes the browser check; a Docker repository's exempt tags save as they are added or removed. No save button.
 */
@Component({
  selector: 'app-version-policy',
  standalone: true,
  templateUrl: './version-policy.component.html',
  imports: [FormsModule, SelectorComponent, RouterLink],
})
export class VersionPolicyComponent implements OnInit {
  @Input() repoType: string;
  @Input() repoName: string;
  @Input() parentForm: FormGroup;
  @Output() fetch = new EventEmitter<void>();

  /** Set directly when a save fails: the selector keeps its own choice otherwise (the old binding is unchanged). */
  @ViewChild(SelectorComponent) selector?: SelectorComponent;

  readonly options = Object.values(POLICY_LABELS);
  readonly calVerPresets = CALVER_PRESETS;

  /** The policy shown; it can be ahead of the stored one while its pattern is still to be typed. */
  policy: VersionPolicy = VersionPolicy.None;
  selectedOption = POLICY_LABELS[VersionPolicy.None];
  pattern = '';
  check: PatternCheck = { error: null, example: null };
  exemptTags: string[] = [];
  newTag = '';
  tagError: string | null = null;

  /** A save is on its way: the controls are locked, so one change sends one request. */
  isSaving = false;

  private storedPolicy: VersionPolicy = VersionPolicy.None;
  private storedPattern = '';
  private storedExemptTags: string[] = [];

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
  ) {}

  get isDocker(): boolean {
    return this.repoType === RepoType.DOCKER;
  }

  get needsPattern(): boolean {
    return this.policy === VersionPolicy.Calver || this.policy === VersionPolicy.Regex;
  }

  ngOnInit(): void {
    this.storedPolicy = this.parentForm.get('versionPolicy')?.value ?? VersionPolicy.None;
    this.storedPattern = this.parentForm.get('versionPattern')?.value ?? '';
    this.storedExemptTags = [...(this.parentForm.get('versionPolicyExemptTags')?.value ?? [])];
    this.showStored();
  }

  /** A policy without a pattern is saved at once; CalVer and Regex wait for a valid pattern. */
  selectPolicy(label: string): void {
    this.showPolicy(this.policyOf(label));

    if (!this.needsPattern) {
      this.pattern = '';
      this.save({ versionPolicy: this.policy, versionPattern: '' });
      return;
    }

    this.pattern = this.policy === this.storedPolicy ? this.storedPattern : '';
    this.checkTyped();
  }

  /** Re-checks the pattern as it is typed. */
  checkTyped(): void {
    const pattern = this.pattern.trim();
    this.check = pattern ? checkPattern(this.policy as 'CALVER' | 'REGEX', pattern) : { error: null, example: null };
  }

  usePreset(preset: string): void {
    this.pattern = preset;
    this.checkTyped();
    this.savePattern();
  }

  /** Saves a valid pattern of CalVer or Regex, unless it is empty or what is stored already. */
  savePattern(): void {
    const pattern = this.pattern.trim();
    this.checkTyped();

    if (!pattern || this.check.error || (pattern === this.storedPattern && this.policy === this.storedPolicy)) {
      return;
    }

    this.save({ versionPolicy: this.policy, versionPattern: pattern });
  }

  /** Adds the typed tags (Enter, a comma or leaving the field) and saves them. */
  addTags(): void {
    const typed = this.newTag
      .split(/[\s,]+/)
      .map((tag) => tag.trim())
      .filter((tag) => tag.length > 0);

    if (typed.length === 0) {
      return;
    }

    const invalid = typed.find((tag) => !isDockerTag(tag));
    if (invalid) {
      this.tagError = `"${invalid}" is not a valid Docker tag`;
      return;
    }

    const tags = [...new Set([...this.exemptTags, ...typed])];
    if (tags.length > 20) {
      this.tagError = 'At most 20 tags';
      return;
    }

    this.newTag = '';
    this.saveTags(tags);
  }

  /** Enter or a comma adds the typed tags. */
  onTagKey(event: KeyboardEvent): void {
    if (event.key === 'Enter' || event.key === ',') {
      event.preventDefault();
      this.addTags();
    }
  }

  removeTag(tag: string): void {
    this.saveTags(this.exemptTags.filter((kept) => kept !== tag));
  }

  private saveTags(tags: string[]): void {
    this.tagError = null;
    if (tags.join(',') === this.storedExemptTags.join(',')) {
      return;
    }

    this.exemptTags = tags;
    // Sent as one string: an empty one clears the tags, an omitted one keeps them.
    this.save({ versionPolicyExemptTags: tags.join(',') });
  }

  private save(form: RepoSettingsForm): void {
    this.isSaving = true;
    saveRepoSetting(this.reposApi.updateRepoSettings(this.repoName, form), {
      saved: () => {
        if (form.versionPolicy) {
          this.storedPolicy = form.versionPolicy;
          this.storedPattern = form.versionPattern ?? '';
        }
        if (form.versionPolicyExemptTags !== undefined) {
          this.storedExemptTags = [...this.exemptTags];
        }
        this.parentForm.patchValue({
          versionPolicy: this.storedPolicy,
          versionPattern: this.storedPattern || null,
          versionPolicyExemptTags: this.storedExemptTags,
        });
        this.showStored();
        this.toastService.show('Version policy saved', 'success');
        this.fetch.emit();
      },
      failed: () => this.showStored(),
      settled: () => (this.isSaving = false),
    });
  }

  /**
   * The one place the shown policy changes: the selector, the hint and the fields all follow it, so the selector can
   * never show a policy the hint does not describe (the selector keeps its own copy, so it is set directly too).
   */
  private showPolicy(policy: VersionPolicy): void {
    this.policy = policy;
    this.selectedOption = POLICY_LABELS[policy];
    if (this.selector) {
      this.selector.selectedOption = this.selectedOption;
    }
  }

  /** Puts the selector and fields back to what the repository has. */
  private showStored(): void {
    this.showPolicy(this.storedPolicy);
    this.pattern = this.storedPattern;
    this.exemptTags = [...this.storedExemptTags];
    this.check =
      this.needsPattern && this.pattern
        ? checkPattern(this.policy as 'CALVER' | 'REGEX', this.pattern)
        : {
            error: null,
            example: null,
          };
  }

  private policyOf(label: string): VersionPolicy {
    const entry = Object.entries(POLICY_LABELS).find(([, shown]) => shown === label);
    return (entry?.[0] as VersionPolicy) ?? VersionPolicy.None;
  }
}
