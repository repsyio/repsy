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

import { FormControl, FormGroup } from '@angular/forms';
import { firstValueFrom, of, throwError } from 'rxjs';

import { ReposApi } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { RepoType } from '../../../../shared/dtos/repo/repo-type';
import { SecurityScanSupportService } from '../../../../shared/services/security-scan-support.service';
import { lastSentForm } from '../testing/repo-settings-spec-helpers';
import { SbomSettingComponent } from './sbom-setting.component';

const REPO = 'acme-repo';

describe('SbomSettingComponent', () => {
  let component: SbomSettingComponent;
  let repoApi: jasmine.SpyObj<ReposApi>;
  let toastService: jasmine.SpyObj<ToastService>;
  let supportService: jasmine.SpyObj<SecurityScanSupportService>;
  let fetchCount: number;

  const parentForm = (sbomEnabled: boolean) =>
    new FormGroup({ securityScanEnabled: new FormControl(true), sbomEnabled: new FormControl(sbomEnabled) });

  beforeEach(() => {
    repoApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['updateRepoSettings']);
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    supportService = jasmine.createSpyObj<SecurityScanSupportService>('SecurityScanSupportService', ['isSupported']);
    repoApi.updateRepoSettings.and.returnValue(of({}) as never);
    supportService.isSupported.and.returnValue(of(false));

    component = new SbomSettingComponent(repoApi, toastService, supportService);
    component.repoName = REPO;
    fetchCount = 0;
    component.fetch.subscribe(() => fetchCount++);
  });

  it('starts from the SBOM setting of the parent form', () => {
    component.repoType = RepoType.NPM;
    component.parentForm = parentForm(false);

    component.ngOnInit();

    expect(component.sbomEnabled).toBeFalse();
  });

  it('is shown for a type the scanner supports', async () => {
    supportService.isSupported.and.returnValue(of(true));
    component.repoType = RepoType.NPM;
    component.parentForm = parentForm(true);

    component.ngOnInit();

    expect(await firstValueFrom(component.isSupported$)).toBeTrue();
  });

  it('is shown for a type whose uploads carry a published SBOM, even when the scanner does not support it', async () => {
    component.repoType = RepoType.PYPI;
    component.parentForm = parentForm(true);

    component.ngOnInit();

    expect(await firstValueFrom(component.isSupported$)).toBeTrue();
  });

  it('is hidden for a type with neither scanning nor published SBOMs', async () => {
    component.repoType = RepoType.CARGO;
    component.parentForm = parentForm(true);

    component.ngOnInit();

    expect(await firstValueFrom(component.isSupported$)).toBeFalse();
  });

  it('sends only the SBOM flag, applies it, refreshes and toasts', () => {
    component.repoType = RepoType.MAVEN;
    component.parentForm = parentForm(true);
    component.ngOnInit();
    component.sbomEnabled = false;

    component.changeSbomEnabled();

    expect(repoApi.updateRepoSettings.calls.mostRecent().args[0]).toBe(REPO);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ sbomEnabled: false });
    expect(component.parentForm.get('sbomEnabled')?.value).toBeFalse();
    expect(toastService.show).toHaveBeenCalledWith('SBOMs are now disabled', 'success');
    expect(fetchCount).toBe(1);
    expect(component.saving).toBeFalse();
  });

  it('puts the toggle back when the save fails', () => {
    repoApi.updateRepoSettings.and.returnValue(throwError(() => new Error('boom')) as never);
    component.repoType = RepoType.MAVEN;
    component.parentForm = parentForm(true);
    component.ngOnInit();
    component.sbomEnabled = false;

    component.changeSbomEnabled();

    expect(component.sbomEnabled).toBeTrue();
    expect(component.parentForm.get('sbomEnabled')?.value).toBeTrue();
    expect(component.saving).toBeFalse();
  });
});
