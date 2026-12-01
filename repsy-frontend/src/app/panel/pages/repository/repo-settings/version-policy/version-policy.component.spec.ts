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

import { FormControl, FormGroup } from '@angular/forms';
import { of, throwError } from 'rxjs';

import { ReposApi, VersionPolicy } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { RepoType } from '../../../../shared/dtos/repo/repo-type';
import { lastSentForm } from '../testing/repo-settings-spec-helpers';
import { VersionPolicyComponent } from './version-policy.component';

const REPO = 'acme-repo';

function parentForm(policy = 'NONE', pattern: string | null = null, exemptTags: string[] = []): FormGroup {
  return new FormGroup({
    allowOverride: new FormControl(true),
    versionPolicy: new FormControl(policy),
    versionPattern: new FormControl(pattern),
    versionPolicyExemptTags: new FormControl(exemptTags),
  });
}

// RPS-2785: the section sends only the version policy fields and keeps the page form in step.
describe('VersionPolicyComponent', () => {
  let component: VersionPolicyComponent;
  let repoApi: jasmine.SpyObj<ReposApi>;
  let toastService: jasmine.SpyObj<ToastService>;

  beforeEach(() => {
    repoApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['updateRepoSettings']);
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    repoApi.updateRepoSettings.and.returnValue(of({}) as never);

    component = new VersionPolicyComponent(repoApi, toastService);
    component.repoName = REPO;
    component.repoType = RepoType.MAVEN;
  });

  it('starts from the policy, pattern and exempt tags of the parent form', () => {
    component.repoType = RepoType.DOCKER;
    component.parentForm = parentForm('REGEX', '[0-9]+', ['latest', 'stable']);
    component.ngOnInit();

    expect(component.form.getRawValue()).toEqual({
      policy: VersionPolicy.Regex,
      pattern: '[0-9]+',
      exemptTags: 'latest, stable',
    });
    expect(component.needsPattern).toBeTrue();
  });

  it('saves SEMVER without a pattern and sends no exempt tags for a non-Docker repository', () => {
    component.parentForm = parentForm();
    component.ngOnInit();
    component.form.controls.policy.setValue(VersionPolicy.Semver);
    component.form.controls.pattern.setValue('left over');

    component.save();

    expect(repoApi.updateRepoSettings.calls.mostRecent().args[0]).toBe(REPO);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicy: 'SEMVER', versionPattern: '' });
    expect(component.parentForm.get('versionPolicy').value).toBe(VersionPolicy.Semver);
    expect(toastService.show).toHaveBeenCalledOnceWith('Version policy saved', 'success');
  });

  it('fills a CalVer preset into the pattern and saves it', () => {
    component.parentForm = parentForm();
    component.ngOnInit();
    component.form.controls.policy.setValue(VersionPolicy.Calver);

    component.usePreset('YYYY.0M.MICRO');
    component.save();

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'CALVER',
      versionPattern: 'YYYY.0M.MICRO',
    });
    expect(component.parentForm.get('versionPattern').value).toBe('YYYY.0M.MICRO');
  });

  it('sends the exempt tags of a Docker repository, split on commas and blanks', () => {
    component.repoType = RepoType.DOCKER;
    component.parentForm = parentForm();
    component.ngOnInit();
    component.form.controls.policy.setValue(VersionPolicy.Semver);
    component.form.controls.exemptTags.setValue(' latest,stable  nightly ,');

    component.save();

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'SEMVER',
      versionPattern: '',
      versionPolicyExemptTags: ['latest', 'stable', 'nightly'],
    });
  });

  it('keeps the page form and unlocks the button when saving fails', () => {
    repoApi.updateRepoSettings.and.returnValue(throwError(() => new Error('boom')));
    component.parentForm = parentForm();
    component.ngOnInit();
    component.form.controls.policy.setValue(VersionPolicy.Semver);

    component.save();

    expect(component.parentForm.get('versionPolicy').value).toBe('NONE');
    expect(component.isSaving).toBeFalse();
    expect(toastService.show).not.toHaveBeenCalled();
  });
});
