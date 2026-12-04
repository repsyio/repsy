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

import { CommonModule, NgOptimizedImage } from '@angular/common';
import { Component, OnDestroy } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { finalize } from 'rxjs/operators';

import { environment } from '../../../../../../../environments/environment';
import { PackageVersionDetail, RepoPermissionInfo, RepoType } from '../../../../../../../generated/api';
import { SpinnerComponent } from '../../../../../../shared/components/spinner/spinner.component';
import { CopyClipboardComponent } from '../../../../../shared/components/copy-clipboard/copy-clipboard.component';
import { MarkdownComponent } from '../../../../../shared/components/markdown/markdown.component';
import { DangerModalService } from '../../../../../shared/components/modals/danger-modal/danger-modal.service';
import { SbomSectionComponent } from '../../../../../shared/components/sbom-section/sbom-section.component';
import { SecurityScanSectionComponent } from '../../../../../shared/components/security-scan-section/security-scan-section.component';
import { ToastService } from '../../../../../shared/components/toast/toast.service';
import { BreadcrumbSecurityLinkService } from '../../../../../shared/services/breadcrumb-security-link.service';
import {
  deleteVersionAndCheckLast$,
  landAfterVersionDelete,
  VERSION_PROBE_SIZE,
  VERSION_PROBE_SORT,
} from '../../../../../shared/utils/version-delete-landing.utils';
import { versionLoadError } from '../../../../../shared/utils/version-load-error.utils';
import { RepoLookupService } from '../../../repo-entry/repo-lookup.service';
import { NpmService } from '../../services/npm.service';

@Component({
  selector: 'app-npm-packages-version-detail',
  standalone: true,
  imports: [
    CommonModule,
    CopyClipboardComponent,
    NgOptimizedImage,
    SpinnerComponent,
    SecurityScanSectionComponent,
    SbomSectionComponent,
    MarkdownComponent,
  ],
  templateUrl: './npm-packages-version-detail.component.html',
})
export class NpmPackagesVersionDetailComponent implements OnDestroy {
  readonly securityRepoType = RepoType.Npm;
  loading = true;
  scopeName: string;
  packageName: string;
  versionName: string;
  installation: string;
  npmrc: string;
  error: string;
  activeRegistry: RepoPermissionInfo;
  private readonly registryChanges$: Subscription;
  versionInfo: PackageVersionDetail;

  constructor(
    private readonly npmService: NpmService,
    private readonly route: ActivatedRoute,
    private readonly router: Router,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
    private readonly breadcrumbSecurityLinkService: BreadcrumbSecurityLinkService,
    private readonly repoLookupService: RepoLookupService,
  ) {
    this.activeRegistry = {} as RepoPermissionInfo;

    this.registryChanges$ = this.npmService.repoChanges$.subscribe((registry: RepoPermissionInfo) => {
      if (registry && this.isRegistryForCurrentRoute(registry)) {
        this.activeRegistry = { ...registry };
        this.loadVersion();
      }
    });
    this.breadcrumbSecurityLinkService.show(RepoType.Npm);
  }

  ngOnDestroy(): void {
    this.registryChanges$.unsubscribe();
    this.breadcrumbSecurityLinkService.clear();
  }

  private isRegistryForCurrentRoute(registry: RepoPermissionInfo): boolean {
    const currentRepo = this.repoLookupService.currentRepo;
    const matches = !!currentRepo && registry.repoName === currentRepo.repoName;

    if (!matches) {
      console.debug('Ignoring stale repo registry emission for a different repo', registry, currentRepo);
    }

    return matches;
  }

  get securityArtifactName(): string {
    return this.scopeName ? `@${this.scopeName}/${this.packageName}` : this.packageName;
  }

  loadVersion(): void {
    this.loading = true;
    this.error = null;

    this.scopeName = this.route.snapshot.paramMap.get('scope');
    this.packageName = this.route.snapshot.paramMap.get('packageName');
    this.versionName = this.route.snapshot.paramMap.get('version');

    if (this.scopeName == '~') {
      this.scopeName = null;
    }

    this.installation = this.scopeName
      ? `npm install @${this.scopeName}/${this.packageName}`
      : `npm install ${this.packageName}`;

    // The trailing slash matters to npm's auth-key matching, like in the Configure modal (RPS-1206).
    const registryUrl = `${environment.repoBaseUrl}/${this.activeRegistry.repoName}/`;
    this.npmrc = this.scopeName ? `@${this.scopeName}:registry=${registryUrl}` : `registry=${registryUrl}`;

    this.npmService
      .fetchPackageVersion(this.packageName, this.scopeName, this.versionName)
      .pipe(
        finalize(() => {
          this.loading = false;
        }),
      )
      .subscribe({
        next: (packageVersionInfo: PackageVersionDetail) => {
          this.versionInfo = packageVersionInfo;
          this.versionInfo.versionName = this.versionName;
        },
        error: (err: unknown) => {
          this.versionInfo = undefined;
          this.error = versionLoadError(err, this.versionName);
        },
      });
  }

  get keywords(): string {
    return (this.versionInfo?.keywords ?? [])
      .map((item) => item.keyword)
      .filter(Boolean)
      .join(', ');
  }

  deleteVersion() {
    this.dangerModalService.show('Delete Version', 'Delete', () => {
      this.loading = true;
      deleteVersionAndCheckLast$(
        this.npmService.searchPackageVersions(
          this.packageName,
          this.scopeName,
          '',
          VERSION_PROBE_SORT,
          0,
          VERSION_PROBE_SIZE,
        ),
        () => this.npmService.deletePackageVersion(this.packageName, this.scopeName, this.versionInfo.versionName),
      )
        .pipe(
          finalize(() => {
            this.loading = false;
          }),
        )
        .subscribe({
          next: (wasLastVersion) => {
            void landAfterVersionDelete(
              this.router,
              this.route,
              this.toastService,
              this.activeRegistry.repoName,
              wasLastVersion,
            );
          },
          error: () => {},
        });
    });
  }
}
