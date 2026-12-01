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
import { FormControl, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

import { ReposApi, RepoSettingsForm, VersionPolicy } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { RepoType } from '../../../../shared/dtos/repo/repo-type';
import { saveRepoSetting } from '../save-repo-setting';

/** The calver.org formats offered as one-click presets (RPS-2785); any other token format can be typed. */
export const CALVER_PRESETS = ['YYYY.0M.0D', 'YYYY.0M.MICRO', 'YY.0M.MICRO', 'YYYY.MM.DD'];

/**
 * Which version names an upload of a new version may use (RPS-2785): any, SemVer, a CalVer format or a regular
 * expression. A Docker repository also lists tags, such as `latest`, that the policy never checks.
 */
@Component({
  selector: 'app-version-policy',
  standalone: true,
  templateUrl: './version-policy.component.html',
  imports: [ReactiveFormsModule, RouterLink],
})
export class VersionPolicyComponent implements OnInit {
  @Input() repoType: string;
  @Input() repoName: string;
  @Input() parentForm: FormGroup;
  @Output() fetch = new EventEmitter<void>();

  readonly policies: VersionPolicy[] = [
    VersionPolicy.None,
    VersionPolicy.Semver,
    VersionPolicy.Calver,
    VersionPolicy.Regex,
  ];
  readonly calVerPresets = CALVER_PRESETS;

  readonly form = new FormGroup({
    policy: new FormControl<VersionPolicy>(VersionPolicy.None, { nonNullable: true }),
    pattern: new FormControl<string>('', { nonNullable: true }),
    exemptTags: new FormControl<string>('', { nonNullable: true }),
  });

  /** A save is on its way: the button is locked, so a double click sends one request. */
  isSaving = false;

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
  ) {}

  get isDocker(): boolean {
    return this.repoType === RepoType.DOCKER;
  }

  get needsPattern(): boolean {
    const policy = this.form.controls.policy.value;
    return policy === VersionPolicy.Calver || policy === VersionPolicy.Regex;
  }

  ngOnInit(): void {
    this.form.setValue({
      policy: this.parentForm.get('versionPolicy')?.value ?? VersionPolicy.None,
      pattern: this.parentForm.get('versionPattern')?.value ?? '',
      exemptTags: (this.parentForm.get('versionPolicyExemptTags')?.value ?? []).join(', '),
    });
  }

  usePreset(preset: string): void {
    this.form.controls.pattern.setValue(preset);
  }

  save(): void {
    const { policy, pattern } = this.form.getRawValue();
    const versionPattern = this.needsPattern ? pattern.trim() : '';
    // Only the fields this section owns are sent: the rest of the form was loaded when the page opened.
    const form: RepoSettingsForm = { versionPolicy: policy, versionPattern };

    // Sent as one string: omitting it keeps the stored tags, an empty string clears them.
    const exemptTags = this.isDocker ? this.exemptTagList() : [];
    if (this.isDocker) {
      form.versionPolicyExemptTags = exemptTags.join(',');
    }

    this.isSaving = true;
    saveRepoSetting(this.reposApi.updateRepoSettings(this.repoName, form), {
      saved: () => {
        this.parentForm.patchValue({
          versionPolicy: policy,
          versionPattern: versionPattern || null,
          versionPolicyExemptTags: exemptTags,
        });
        this.toastService.show('Version policy saved', 'success');
        this.fetch.emit();
      },
      failed: () => {},
      settled: () => (this.isSaving = false),
    });
  }

  /** The exempt tags as typed: comma or whitespace separated, blanks dropped. */
  private exemptTagList(): string[] {
    return this.form.controls.exemptTags.value
      .split(/[\s,]+/)
      .map((tag) => tag.trim())
      .filter((tag) => tag.length > 0);
  }
}
