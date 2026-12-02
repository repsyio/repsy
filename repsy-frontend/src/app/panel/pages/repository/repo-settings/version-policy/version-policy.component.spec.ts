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
import { SelectorComponent } from '../../../../shared/components/selector/selector.component';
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

// RPS-2785: labelled rows; the selector saves at once, a valid pattern when it is entered, tags as they change.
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
    open(RepoType.DOCKER, parentForm('CALVER', 'YYYY.0M.MICRO', ['latest', 'stable']));

    expect(component.selectedOption).toBe('CalVer');
    expect(component.pattern).toBe('YYYY.0M.MICRO');
    expect(component.check.error).toBeNull();
    expect(component.check.example).toMatch(/^\d{4}\.\d{2}\.0$/);
    expect(component.exemptTags).toEqual(['latest', 'stable']);
  });

  it('saves SemVer as soon as it is chosen, without a pattern', () => {
    open(RepoType.MAVEN, parentForm());

    component.selectPolicy('SemVer');

    expect(repoApi.updateRepoSettings.calls.mostRecent().args[0]).toBe(REPO);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicy: 'SEMVER', versionPattern: '' });
    expect(component.policy).toBe(VersionPolicy.Semver);
    expect(toastService.show).toHaveBeenCalledOnceWith('Version policy saved', 'success');
  });

  it('waits for a pattern after CalVer is chosen, and a preset saves it', () => {
    open(RepoType.NPM, parentForm());

    component.selectPolicy('CalVer');
    expect(repoApi.updateRepoSettings).not.toHaveBeenCalled();

    component.usePreset('YYYY.0M.MICRO');

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'CALVER',
      versionPattern: 'YYYY.0M.MICRO',
    });
  });

  it('shows the error of an invalid pattern and does not send it', () => {
    open(RepoType.NPM, parentForm());
    component.selectPolicy('CalVer');

    component.pattern = 'htrhfervger54tr';
    component.checkTyped();
    component.savePattern();

    expect(component.check.error).toContain('is not a CalVer token');
    expect(repoApi.updateRepoSettings).not.toHaveBeenCalled();
  });

  it('saves a valid regex once, and not an empty or unchanged one', () => {
    open(RepoType.MAVEN, parentForm());
    component.selectPolicy('regex');

    component.pattern = '  ';
    component.savePattern();
    component.pattern = '[0-9]+\\.[0-9]+';
    component.savePattern();
    component.savePattern();

    expect(repoApi.updateRepoSettings).toHaveBeenCalledTimes(1);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({
      versionPolicy: 'REGEX',
      versionPattern: '[0-9]+\\.[0-9]+',
    });
  });

  it('adds typed Docker tags as chips and saves them as one string', () => {
    open(RepoType.DOCKER, parentForm('SEMVER', null, ['latest']));

    component.newTag = 'stable, nightly';
    component.addTags();

    expect(component.exemptTags).toEqual(['latest', 'stable', 'nightly']);
    expect(component.newTag).toBe('');
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicyExemptTags: 'latest,stable,nightly' });
  });

  it('removes a chip and saves, and refuses an invalid tag without sending it', () => {
    open(RepoType.DOCKER, parentForm('SEMVER', null, ['latest', 'stable']));

    component.removeTag('stable');
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicyExemptTags: 'latest' });

    component.newTag = '-bad';
    component.addTags();
    expect(component.tagError).toBe('"-bad" is not a valid Docker tag');
    expect(repoApi.updateRepoSettings).toHaveBeenCalledTimes(1);
  });

  it('adds the typed tag on Enter or a comma', () => {
    open(RepoType.DOCKER, parentForm());
    component.newTag = 'latest';
    const comma = new KeyboardEvent('keydown', { key: ',' });

    component.onTagKey(comma);

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ versionPolicyExemptTags: 'latest' });
  });

  it('keeps the selector on the policy the hint describes, as each choice is made', () => {
    open(RepoType.DOCKER, parentForm());
    component.selector = { selectedOption: 'any' } as SelectorComponent;

    component.selectPolicy('CalVer');
    expect(component.policy).toBe(VersionPolicy.Calver);
    expect(component.selector.selectedOption).toBe('CalVer');

    component.selectPolicy('regex');
    expect(component.policy).toBe(VersionPolicy.Regex);
    expect(component.selector.selectedOption).toBe('regex');
  });

  it('puts the selector back to the stored policy when saving fails', () => {
    repoApi.updateRepoSettings.and.returnValue(throwError(() => new Error('boom')));
    open(RepoType.MAVEN, parentForm('SEMVER'));
    component.selector = { selectedOption: 'any' } as SelectorComponent;

    component.selectPolicy('any');

    expect(component.selectedOption).toBe('SemVer');
    expect(component.selector.selectedOption).toBe('SemVer');
    expect(component.policy).toBe(VersionPolicy.Semver);
    expect(component.isSaving).toBeFalse();
    expect(toastService.show).not.toHaveBeenCalled();
  });
});
