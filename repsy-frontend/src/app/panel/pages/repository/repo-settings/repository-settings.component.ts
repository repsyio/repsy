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

import { NgOptimizedImage } from '@angular/common';
import { Component, OnDestroy, OnInit } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterModule } from '@angular/router';
import { Subscription } from 'rxjs';
import { filter, finalize, switchMap } from 'rxjs/operators';

import { RepoPermissionInfo, ReposApi, RepoSettingsInfo } from '../../../../../generated/api';
import { SpinnerComponent } from '../../../../shared/components/spinner/spinner.component';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { RepoType } from '../../../shared/dtos/repo/repo-type';
import { RepoLookupService } from '../repo-entry/repo-lookup.service';
import { CleanupPolicyComponent } from './cleanup-policy/cleanup-policy.component';
import { DeleteOrphanLayersComponent } from './delete-orphan-layers/delete-orphan-layers.component';
import { DeleteRepoComponent } from './delete-repo/delete-repo.component';
import { DeleteUntaggedManifestsComponent } from './delete-untagged-manifests/delete-untagged-manifests.component';
import { DeployTokenComponent } from './deploy-token/deploy-token.component';
import { DigestOnlyPullComponent } from './digest-only-pull/digest-only-pull.component';
import { MavenVersionAllowanceComponent } from './maven-version-allowance/maven-version-allowance.component';
import { PackageOverrideComponent } from './package-override/package-override.component';
import { ProxyComponent } from './proxy/proxy.component';
import { RepoAuditLogComponent } from './repo-audit-log/repo-audit-log.component';
import { RepoInfoComponent } from './repo-info/repo-info.component';
import { RepoStorageComponent } from './repo-storage/repo-storage.component';
import { RepoUsersComponent } from './repo-users/repo-users.component';
import { RetentionPolicyComponent } from './retention-policy/retention-policy.component';
import { SbomSettingComponent } from './sbom-setting/sbom-setting.component';
import { SignatureComponent } from './signature/signature.component';
import { VersionPolicyComponent } from './version-policy/version-policy.component';
import { VisibilityComponent } from './visibility/visibility.component';
import { VulnerabilityScanningComponent } from './vulnerability-scanning/vulnerability-scanning.component';

@Component({
  selector: 'app-repository-settings',
  templateUrl: './repository-settings.component.html',
  standalone: true,
  imports: [
    RouterModule,
    ReactiveFormsModule,
    SpinnerComponent,
    VisibilityComponent,
    RepoInfoComponent,
    NgOptimizedImage,
    DeleteRepoComponent,
    CleanupPolicyComponent,
    RetentionPolicyComponent,
    RepoAuditLogComponent,
    RepoUsersComponent,
    DeleteUntaggedManifestsComponent,
    DeleteOrphanLayersComponent,
    MavenVersionAllowanceComponent,
    RepoStorageComponent,
    PackageOverrideComponent,
    DigestOnlyPullComponent,
    VersionPolicyComponent,
    VulnerabilityScanningComponent,
    SbomSettingComponent,
    SignatureComponent,
    DeployTokenComponent,
    ProxyComponent,
  ],
})
export class RepositorySettingsComponent implements OnInit, OnDestroy {
  loading = true;

  repoType: string;
  activeRepository: RepoPermissionInfo;
  repositorySettings: RepoSettingsInfo;
  mavenRepositorySettings: RepoSettingsInfo;

  private repoContext$: Subscription;

  generalSettingsForm: FormGroup;
  mavenSettingsForm: FormGroup;

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
    private readonly router: Router,
    private readonly repoLookupService: RepoLookupService,
  ) {
    this.generalSettingsForm = new FormGroup({
      privateRepository: new FormControl(false, [Validators.required]),
      allowOverride: new FormControl(true, [Validators.required]),
      securityScanEnabled: new FormControl(true, [Validators.required]),
      sbomEnabled: new FormControl(true),
      digestOnlyPull: new FormControl(false),
      versionPolicy: new FormControl('NONE'),
      versionPattern: new FormControl<string | null>(null),
      versionPolicyExemptTags: new FormControl<string[]>([]),
    });

    this.mavenSettingsForm = new FormGroup({
      privateRepository: new FormControl(false, [Validators.required]),
      releases: new FormControl(false, [Validators.required]),
      snapshots: new FormControl(false, [Validators.required]),
      allowOverride: new FormControl(true, [Validators.required]),
      securityScanEnabled: new FormControl(true, [Validators.required]),
      sbomEnabled: new FormControl(true),
      pgpVerifyAllSignaturesEnabled: new FormControl(false),
      pgpKeyServerLookupEnabled: new FormControl(true),
      versionPolicy: new FormControl('NONE'),
      versionPattern: new FormControl<string | null>(null),
      versionPolicyExemptTags: new FormControl<string[]>([]),
    });
  }

  ngOnInit(): void {
    this.repoContext$ = this.repoLookupService.currentRepo$
      .pipe(
        filter((context) => !!context),
        switchMap((context) => {
          this.repoType = context.repoType;
          return this.reposApi.getRepoPermissions(context.repoName);
        }),
      )
      .subscribe((repo: RepoPermissionInfo) => {
        this.loading = true;
        this.activeRepository = repo;
        if (this.activeRepository.canManage) {
          this.getRepoSettings();
        } else {
          this.router.navigate(['/repositories']);
        }
      });
  }

  ngOnDestroy(): void {
    if (this.repoContext$) {
      this.repoContext$.unsubscribe();
    }
  }

  getRepoSettings() {
    this.reposApi
      .getRepoSettings(this.activeRepository.repoName)
      .pipe(
        finalize(() => {
          this.loading = false;
        }),
      )
      .subscribe({
        next: (res: RepoSettingsInfo) => {
          if (this.repoType === RepoType.MAVEN) {
            this.mavenRepositorySettings = res;
            this.mavenSettingsForm.patchValue({
              privateRepository: this.mavenRepositorySettings.privateRepo,
              ...this.mavenRepositorySettings,
            });
          } else if (this.repoType === RepoType.NUGET) {
            this.repositorySettings = res as RepoSettingsInfo;
            this.mavenSettingsForm.patchValue({
              privateRepository: this.repositorySettings.privateRepo,
              ...this.repositorySettings,
            });
          } else {
            this.repositorySettings = res as RepoSettingsInfo;
            this.generalSettingsForm.patchValue({
              privateRepository: this.repositorySettings.privateRepo,
              ...this.repositorySettings,
            });
          }
        },
        error: () => {},
      });
  }
}
