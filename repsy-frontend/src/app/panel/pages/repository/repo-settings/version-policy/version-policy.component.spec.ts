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

// RPS-2785: laid out like Version Allowance; the selector saves at once, a pattern when it is entered.
describe('VersionPolicyComponent', () => {
  let component: VersionPolicyComponent;
  let repoApi: jasmine.SpyObj<ReposApi>;
  let toastService: jasmine.SpyObj<ToastService>;

  function open(type: string, form: FormGroup): void {
    component.repoType = type;
    component.parentForm = form;
    component.ngOnInit();
  }

  beforeEach(() => {
    repoApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['updateRepoSettings']);
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    repoApi.updateRepoSettings.and.returnValue(of({}) as never);

    component = new VersionPolicyComponent(repoApi, toastService);
    component.repoName = REPO;
  });

  it('starts from the stored policy, pattern and exempt tags', () => {
    open(RepoType.DOCKER, parentForm('REGEX', '[0-9]+', ['latest', 'stable']));

    expect(component.selectedOption).toBe('regex');
    expect(component.pattern).toBe('[0-9]+');
    expect(component.exemptTags).toBe('latest, stable');
    expect(component.needsPattern).toBeTrue();
  });

  it('saves SemVer as soon as it is chosen, without a pattern', () => {
    open(RepoType.MAVEN, parentForm());

    component.selectPolicy('SemVer');

    expect(repoApi.updateRepoSettings.calls.mostRecent().args[0]).toBe(REPO);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicy: 'SEMVER', versionPattern: '' });
    expect(component.parentForm.get('versionPolicy').value).toBe(VersionPolicy.Semver);
    expect(toastService.show).toHaveBeenCalledOnceWith('Version policy saved', 'success');
  });

  it('waits for a pattern after CalVer is chosen, and a preset saves it', () => {
    open(RepoType.NPM, parentForm());

    component.selectPolicy('CalVer');
    expect(repoApi.updateRepoSettings).not.toHaveBeenCalled();
    expect(component.needsPattern).toBeTrue();

    component.usePreset('YYYY.0M.MICRO');

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'CALVER',
      versionPattern: 'YYYY.0M.MICRO',
    });
    expect(component.parentForm.get('versionPattern').value).toBe('YYYY.0M.MICRO');
  });

  it('saves a typed regex once, and not an empty or unchanged one', () => {
    open(RepoType.MAVEN, parentForm());
    component.selectPolicy('regex');

    component.pattern = '  ';
    component.savePattern();
    expect(repoApi.updateRepoSettings).not.toHaveBeenCalled();

    component.pattern = '[0-9]+\\.[0-9]+';
    component.savePattern();
    component.savePattern();

    expect(repoApi.updateRepoSettings).toHaveBeenCalledTimes(1);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'REGEX',
      versionPattern: '[0-9]+\\.[0-9]+',
    });
  });

  it('saves the exempt tags of a Docker repository as one string, and not when unchanged', () => {
    open(RepoType.DOCKER, parentForm('SEMVER', null, ['latest']));

    component.exemptTags = 'latest';
    component.saveExemptTags();
    expect(repoApi.updateRepoSettings).not.toHaveBeenCalled();

    component.exemptTags = ' latest,stable  nightly ,';
    component.saveExemptTags();

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicyExemptTags: 'latest,stable,nightly' });
    expect(component.parentForm.get('versionPolicyExemptTags').value).toEqual(['latest', 'stable', 'nightly']);
  });

  it('goes back to the stored policy when saving fails', () => {
    repoApi.updateRepoSettings.and.returnValue(throwError(() => new Error('boom')));
    open(RepoType.MAVEN, parentForm('SEMVER'));

    component.selectPolicy('any');

    expect(component.selectedOption).toBe('SemVer');
    expect(component.policy).toBe(VersionPolicy.Semver);
    expect(component.parentForm.get('versionPolicy').value).toBe('SEMVER');
    expect(component.isSaving).toBeFalse();
    expect(toastService.show).not.toHaveBeenCalled();
  });
});
