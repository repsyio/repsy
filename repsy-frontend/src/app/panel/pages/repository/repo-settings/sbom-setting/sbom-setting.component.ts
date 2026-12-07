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

import { CommonModule } from '@angular/common';
import { Component, EventEmitter, Input, OnInit, Output } from '@angular/core';
import { FormGroup } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Observable } from 'rxjs';
import { map } from 'rxjs/operators';

import { ReposApi, RepoSettingsForm } from '../../../../../../generated/api';
import { PUBLISHED_SBOM_REPO_TYPES } from '../../../../../shared/constants/sbom-repo-types';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { ToggleComponent } from '../../../../shared/components/toggle/toggle.component';
import { SecurityScanSupportService } from '../../../../shared/services/security-scan-support.service';
import { toApiRepoType } from '../../../../shared/utils/repo-api-type';
import { saveRepoSetting } from '../save-repo-setting';

/** Turns the SBOMs of a repo on and off (RPS-2837): both the published ones and the ones a scan makes. */
@Component({
  selector: 'app-sbom-setting',
  standalone: true,
  templateUrl: './sbom-setting.component.html',
  imports: [CommonModule, ToggleComponent, RouterLink],
})
export class SbomSettingComponent implements OnInit {
  @Input() repoType: string;
  @Input() repoName: string;
  @Input() parentForm: FormGroup;
  @Output() fetch = new EventEmitter<void>();

  sbomEnabled: boolean;
  isSupported$: Observable<boolean>;

  /** A save is on its way: the toggle is locked, so a double click sends one request. */
  saving = false;

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
    private readonly securityScanSupportService: SecurityScanSupportService,
  ) {}

  ngOnInit(): void {
    this.sbomEnabled = this.parentForm.get('sbomEnabled')?.value ?? true;
    const apiType = toApiRepoType(this.repoType) ?? this.repoType;
    this.isSupported$ = this.securityScanSupportService
      .isSupported(this.repoType)
      .pipe(map((scanned) => scanned || PUBLISHED_SBOM_REPO_TYPES.has(apiType)));
  }

  changeSbomEnabled() {
    const sbomEnabled = this.sbomEnabled;

    this.saving = true;

    // Only the field this toggle owns is sent: the rest of the form was loaded when the page opened.
    const form: RepoSettingsForm = { sbomEnabled };

    saveRepoSetting(this.reposApi.updateRepoSettings(this.repoName, form), {
      saved: () => {
        this.parentForm.get('sbomEnabled')?.setValue(sbomEnabled);
        this.toastService.show(`SBOMs are now ${sbomEnabled ? 'enabled' : 'disabled'}`, 'success');
        this.fetch.emit();
      },
      failed: () => (this.sbomEnabled = !sbomEnabled),
      settled: () => (this.saving = false),
    });
  }
}
