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
import { FormGroup, ReactiveFormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';

import { ReposApi, RepoSettingsForm } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { ToggleComponent } from '../../../../shared/components/toggle/toggle.component';
import { saveRepoSetting } from '../save-repo-setting';

/** Docker only (RPS-2784): when on, a manifest is pulled by digest only and a pull by tag is refused. */
@Component({
  selector: 'app-digest-only-pull',
  standalone: true,
  templateUrl: './digest-only-pull.component.html',
  imports: [ReactiveFormsModule, ToggleComponent, RouterLink],
})
export class DigestOnlyPullComponent implements OnInit {
  @Input() repoName: string;
  @Input() parentForm: FormGroup;
  @Output() fetch = new EventEmitter<void>();

  digestOnlyPull: boolean;

  /** A save is on its way: the toggle is locked, so a double click sends one request. */
  isSaving = false;

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
  ) {}

  ngOnInit(): void {
    this.digestOnlyPull = this.parentForm.get('digestOnlyPull')?.value ?? false;
  }

  changeDigestOnlyPull() {
    const digestOnlyPull = this.digestOnlyPull;

    this.isSaving = true;

    // Only the field this toggle owns is sent: the rest of the form was loaded when the page opened.
    const form: RepoSettingsForm = { digestOnlyPull };

    saveRepoSetting(this.reposApi.updateRepoSettings(this.repoName, form), {
      saved: () => {
        this.parentForm.get('digestOnlyPull')?.setValue(digestOnlyPull);
        this.toastService.show(
          digestOnlyPull ? 'Images can now be pulled by digest only' : 'Images can be pulled by tag again',
          'success',
        );
        this.fetch.emit();
      },
      failed: () => (this.digestOnlyPull = !digestOnlyPull),
      settled: () => (this.isSaving = false),
    });
  }
}
