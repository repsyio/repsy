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

import { Component, EventEmitter, Input, OnInit, Output } from '@angular/core';
import { FormGroup, FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

import { ReposApi, RepoSettingsForm, VersionPolicy } from '../../../../../../generated/api';
import { SelectorComponent } from '../../../../shared/components/selector/selector.component';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { RepoType } from '../../../../shared/dtos/repo/repo-type';
import { saveRepoSetting } from '../save-repo-setting';

/** The calver.org formats offered as one-click presets (RPS-2785); any other token format can be typed. */
export const CALVER_PRESETS = ['YYYY.0M.0D', 'YYYY.0M.MICRO', 'YY.0M.MICRO', 'YYYY.MM.DD'];

/** What the selector shows for each policy, in the order it lists them. */
export const POLICY_LABELS: Record<VersionPolicy, string> = {
  [VersionPolicy.None]: 'any',
  [VersionPolicy.Semver]: 'SemVer',
  [VersionPolicy.Calver]: 'CalVer',
  [VersionPolicy.Regex]: 'regex',
};

/**
 * Which version names an upload of a new version may use (RPS-2785), laid out like Version Allowance: the selector
 * saves at once; CalVer and Regex save when their pattern is entered (Enter, leaving the field or a preset), and a
 * Docker repository's exempt tags save the same way. There is no save button.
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

  readonly options = Object.values(POLICY_LABELS);
  readonly calVerPresets = CALVER_PRESETS;

  /** The policy the selector shows; it can be ahead of the stored one while a pattern is still to be typed. */
  policy: VersionPolicy = VersionPolicy.None;
  selectedOption = POLICY_LABELS[VersionPolicy.None];
  pattern = '';
  exemptTags = '';

  /** A save is on its way: the selector and fields are locked, so one change sends one request. */
  isSaving = false;

  private storedPolicy: VersionPolicy = VersionPolicy.None;
  private storedPattern = '';
  private storedExemptTags = '';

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
    this.storedExemptTags = (this.parentForm.get('versionPolicyExemptTags')?.value ?? []).join(', ');
    this.showStored();
  }

  /** A policy without a pattern is saved at once; CalVer and Regex wait for their pattern. */
  selectPolicy(label: string): void {
    this.policy = this.policyOf(label);

    if (!this.needsPattern) {
      this.pattern = '';
      this.save({ versionPolicy: this.policy, versionPattern: '' });
      return;
    }

    this.pattern = this.policy === this.storedPolicy ? this.storedPattern : '';
  }

  usePreset(preset: string): void {
    this.pattern = preset;
    this.savePattern();
  }

  /** Saves the typed pattern of CalVer or Regex, unless it is empty or what is stored already. */
  savePattern(): void {
    const pattern = this.pattern.trim();

    if (!pattern || (pattern === this.storedPattern && this.policy === this.storedPolicy)) {
      return;
    }

    this.save({ versionPolicy: this.policy, versionPattern: pattern });
  }

  /** Saves a Docker repository's exempt tags, sent as one string so that an empty one clears them. */
  saveExemptTags(): void {
    const tags = this.exemptTagList().join(', ');

    if (tags === this.storedExemptTags) {
      return;
    }

    this.save({ versionPolicyExemptTags: this.exemptTagList().join(',') });
  }

  private save(form: RepoSettingsForm): void {
    this.isSaving = true;
    saveRepoSetting(this.reposApi.updateRepoSettings(this.repoName, form), {
      saved: () => {
        this.storedPolicy = form.versionPolicy ?? this.storedPolicy;
        this.storedPattern = form.versionPolicy ? (form.versionPattern ?? '') : this.storedPattern;
        this.storedExemptTags =
          form.versionPolicyExemptTags === undefined ? this.storedExemptTags : this.exemptTagList().join(', ');
        this.parentForm.patchValue({
          versionPolicy: this.storedPolicy,
          versionPattern: this.storedPattern || null,
          versionPolicyExemptTags: this.storedExemptTags ? this.storedExemptTags.split(', ') : [],
        });
        this.showStored();
        this.toastService.show('Version policy saved', 'success');
        this.fetch.emit();
      },
      failed: () => this.showStored(),
      settled: () => (this.isSaving = false),
    });
  }

  /** Puts the selector and fields back to what the repository has. */
  private showStored(): void {
    this.policy = this.storedPolicy;
    this.selectedOption = POLICY_LABELS[this.storedPolicy];
    this.pattern = this.storedPattern;
    this.exemptTags = this.storedExemptTags;
  }

  private policyOf(label: string): VersionPolicy {
    const entry = Object.entries(POLICY_LABELS).find(([, shown]) => shown === label);
    return (entry?.[0] as VersionPolicy) ?? VersionPolicy.None;
  }

  /** The exempt tags as typed: comma or whitespace separated, blanks dropped. */
  private exemptTagList(): string[] {
    return this.exemptTags
      .split(/[\s,]+/)
      .map((tag) => tag.trim())
      .filter((tag) => tag.length > 0);
  }
}
