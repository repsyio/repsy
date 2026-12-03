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

import { DatePipe } from '@angular/common';
import { Component, Input, OnInit } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { finalize } from 'rxjs/operators';

import {
  RepoPermissionInfo,
  RetentionPolicyApi,
  RetentionPolicyForm,
  RetentionPolicyItem,
  RetentionPreviewInfo,
  RetentionRunItem,
  RetentionRunVersionItem,
} from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { ToggleComponent } from '../../../../shared/components/toggle/toggle.component';
import { ByteFormatter } from '../../../../shared/utils/byte-formatter';

const RUNS_PAGE_SIZE = 5;
const RUN_VERSIONS_PAGE_SIZE = 50;

@Component({
  selector: 'app-retention-policy',
  templateUrl: './retention-policy.component.html',
  standalone: true,
  imports: [DatePipe, ReactiveFormsModule, RouterLink, ToggleComponent],
})
export class RetentionPolicyComponent implements OnInit {
  @Input() activeRepository: RepoPermissionInfo;
  @Input() repoType: string;

  loading = true;
  submitting = false;
  editMode = false;
  previewing = false;
  policy?: RetentionPolicyItem;
  preview?: RetentionPreviewInfo;
  runs: RetentionRunItem[] = [];
  openRunId?: string;
  runVersions: RetentionRunVersionItem[] = [];

  readonly cadenceOptions: { value: RetentionPolicyForm.CadenceEnum; label: string }[] = [
    { value: 'DAILY', label: 'Every day' },
    { value: 'WEEKLY', label: 'Every week' },
    { value: 'BIWEEKLY', label: 'Every two weeks' },
    { value: 'MONTHLY', label: 'Every month' },
    { value: 'QUARTERLY', label: 'Every quarter' },
  ];
  readonly keepNOptions = [1, 3, 5, 10, 25, 50, 100];
  readonly olderThanOptions = [
    { value: 0, label: 'Any age' },
    { value: 7, label: '7 days' },
    { value: 14, label: '14 days' },
    { value: 30, label: '30 days' },
    { value: 90, label: '90 days' },
    { value: 180, label: '180 days' },
    { value: 365, label: '365 days' },
  ];

  readonly form: ReturnType<RetentionPolicyComponent['buildForm']>;

  constructor(
    private readonly fb: FormBuilder,
    private readonly api: RetentionPolicyApi,
    private readonly toastService: ToastService,
  ) {
    this.form = this.buildForm();
  }

  ngOnInit(): void {
    this.load();
    this.loadRuns();
  }

  get enabled(): boolean {
    return this.policy?.enabled === true;
  }

  get cadenceLabel(): string {
    return this.cadenceOptions.find((o) => o.value === this.policy?.cadence)?.label.toLowerCase() ?? '';
  }

  /** One line on what the saved policy does. */
  get statusText(): string {
    const policy = this.policy;
    if (!policy?.enabled) {
      return 'Retention does not run';
    }

    const versions = policy.keepLastN === 1 ? 'version' : 'versions';
    const age = policy.keepDays > 0 ? ` and anything younger than ${policy.keepDays} days` : '';

    return `Retention runs ${this.cadenceLabel}: keeps the newest ${policy.keepLastN} ${versions} of every package${age}`;
  }

  /** What deleting a version means for the clients of this format, when it is worth saying. */
  get formatHint(): string | undefined {
    switch (this.repoType) {
      case 'maven':
        return 'Old SNAPSHOT builds are pruned per SNAPSHOT version; "prereleases only" limits the policy to them.';
      case 'cargo':
        return 'A deleted crate version is gone, not yanked: a Cargo.lock that pins it no longer resolves.';
      case 'golang':
        return 'A deleted module version is gone: builds whose go.sum pins it no longer resolve.';
      case 'npm':
        return 'A version a dist-tag points to (such as latest) is never deleted.';
      default:
        return undefined;
    }
  }

  /**
   * The size of what the preview would delete. Some formats (npm, PyPI, NuGet, Ruby, Go, Cargo) do
   * not store the size of a version, so the total only counts the versions whose size is known.
   */
  get previewSizeText(): string {
    const versions = this.preview?.versions ?? [];
    const known = versions.filter((v) => v.size !== undefined && v.size !== null).length;

    if (versions.length > 0 && known === 0) {
      return 'size unknown';
    }

    const total = this.formatBytes(this.preview?.totalBytes);

    return known < versions.length ? `at least ${total}` : total;
  }

  formatBytes(bytes: number | undefined): string {
    return ByteFormatter.formatBytes(bytes ?? 0);
  }

  toggleEditMode(): void {
    this.editMode = !this.editMode;
    this.preview = undefined;
    if (!this.editMode && this.policy) {
      this.patchForm(this.policy);
    }
  }

  onToggleChange(enabled: boolean): void {
    this.submitting = true;
    this.api
      .updateRetentionPolicyStatus(this.activeRepository.repoName, { enabled })
      .pipe(finalize(() => (this.submitting = false)))
      .subscribe({
        next: (policy) => {
          this.setPolicy(policy);
          this.toastService.show(enabled ? 'Retention policy enabled.' : 'Retention policy disabled.', 'success');
        },
        // The error interceptor toasts; the toggle goes back to what the server has.
        error: () => this.setPolicy(this.policy),
      });
  }

  onPreview(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    this.previewing = true;
    this.api
      .previewRetentionPolicy(this.activeRepository.repoName, this.formBody())
      .pipe(finalize(() => (this.previewing = false)))
      .subscribe({
        next: (preview) => (this.preview = preview),
        error: () => {},
      });
  }

  save(): void {
    if (!this.enabled) {
      this.toastService.show('Policy is disabled. Enable it before updating.', 'error');
      return;
    }
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }

    this.submitting = true;
    this.api
      .updateRetentionPolicy(this.activeRepository.repoName, this.formBody())
      .pipe(finalize(() => (this.submitting = false)))
      .subscribe({
        next: (policy) => {
          this.setPolicy(policy);
          this.editMode = false;
          this.preview = undefined;
          this.toastService.show('Retention policy saved successfully!', 'success');
        },
        error: () => {},
      });
  }

  onRunNow(): void {
    this.submitting = true;
    this.api
      .runRetentionPolicy(this.activeRepository.repoName)
      .pipe(finalize(() => (this.submitting = false)))
      .subscribe({
        next: () => this.toastService.show('The retention policy runs within a minute.', 'success'),
        error: () => {},
      });
  }

  onRefreshRuns(): void {
    this.loadRuns();
  }

  onToggleRun(run: RetentionRunItem): void {
    if (this.openRunId === run.id) {
      this.openRunId = undefined;
      this.runVersions = [];
      return;
    }

    this.openRunId = run.id;
    this.runVersions = [];
    this.api.listRetentionRunVersions(this.activeRepository.repoName, run.id, 0, RUN_VERSIONS_PAGE_SIZE).subscribe({
      next: (page) => (this.runVersions = page.content),
      error: () => {},
    });
  }

  private formBody(): RetentionPolicyForm {
    const value = this.form.getRawValue();

    return {
      cadence: value.cadence,
      packageRegex: value.packageRegex,
      keepVersionRegex: value.keepVersionRegex || undefined,
      keepLastN: Number(value.keepLastN),
      keepDays: Number(value.keepDays),
      prereleaseOnly: value.prereleaseOnly,
    };
  }

  private buildForm() {
    return this.fb.group({
      cadence: this.fb.nonNullable.control<RetentionPolicyForm.CadenceEnum>('WEEKLY', [Validators.required]),
      packageRegex: this.fb.nonNullable.control('.*', [Validators.required, Validators.maxLength(255)]),
      keepVersionRegex: this.fb.nonNullable.control('', [Validators.maxLength(255)]),
      keepLastN: this.fb.nonNullable.control(10, [Validators.required, Validators.min(1), Validators.max(1000)]),
      keepDays: this.fb.nonNullable.control(30, [Validators.required, Validators.min(0), Validators.max(3650)]),
      prereleaseOnly: this.fb.nonNullable.control(false),
    });
  }

  private load(): void {
    this.api
      .getRetentionPolicy(this.activeRepository.repoName)
      .pipe(finalize(() => (this.loading = false)))
      .subscribe({
        next: (policy) => this.setPolicy(policy),
        error: () => {},
      });
  }

  private loadRuns(): void {
    this.api.listRetentionRuns(this.activeRepository.repoName, 0, RUNS_PAGE_SIZE).subscribe({
      next: (page) => (this.runs = page.content),
      error: () => {},
    });
  }

  private setPolicy(policy: RetentionPolicyItem | undefined): void {
    this.policy = policy;
    if (policy) {
      this.patchForm(policy);
    }
  }

  private patchForm(policy: RetentionPolicyItem): void {
    this.form.reset({
      cadence: policy.cadence,
      packageRegex: policy.packageRegex,
      keepVersionRegex: policy.keepVersionRegex ?? '',
      keepLastN: policy.keepLastN,
      keepDays: policy.keepDays,
      prereleaseOnly: policy.prereleaseOnly,
    });
  }
}
