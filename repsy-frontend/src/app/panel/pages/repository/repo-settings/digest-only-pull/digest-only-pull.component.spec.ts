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
import { of, Subject, throwError } from 'rxjs';

import { ReposApi } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { lastSentForm } from '../testing/repo-settings-spec-helpers';
import { DigestOnlyPullComponent } from './digest-only-pull.component';

const REPO = 'acme-images';

function parentForm(digestOnlyPull: boolean): FormGroup {
  return new FormGroup({
    privateRepository: new FormControl(true),
    allowOverride: new FormControl(false),
    securityScanEnabled: new FormControl(true),
    digestOnlyPull: new FormControl(digestOnlyPull),
  });
}

describe('DigestOnlyPullComponent', () => {
  let component: DigestOnlyPullComponent;
  let repoApi: jasmine.SpyObj<ReposApi>;
  let toastService: jasmine.SpyObj<ToastService>;
  let fetchCount: number;

  beforeEach(() => {
    repoApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['updateRepoSettings']);
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    repoApi.updateRepoSettings.and.returnValue(of({}) as never);

    component = new DigestOnlyPullComponent(repoApi, toastService);
    component.repoName = REPO;
    fetchCount = 0;
    component.fetch.subscribe(() => fetchCount++);
  });

  it('starts from the setting of the parent form', () => {
    component.parentForm = parentForm(true);
    component.ngOnInit();

    expect(component.digestOnlyPull).toBeTrue();
  });

  it('switches it on and sends only this setting', () => {
    component.parentForm = parentForm(false);
    component.ngOnInit();
    component.digestOnlyPull = true;

    component.changeDigestOnlyPull();

    expect(repoApi.updateRepoSettings.calls.mostRecent().args[0]).toBe(REPO);
    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ digestOnlyPull: true });
    expect(component.parentForm.get('digestOnlyPull').value).toBeTrue();
    expect(toastService.show).toHaveBeenCalledOnceWith('Images can now be pulled by digest only', 'success');
    expect(fetchCount).toBe(1);
  });

  it('switches it off again', () => {
    component.parentForm = parentForm(true);
    component.ngOnInit();
    component.digestOnlyPull = false;

    component.changeDigestOnlyPull();

    expect(lastSentForm(repoApi.updateRepoSettings, 1)).toEqual({ digestOnlyPull: false });
    expect(toastService.show).toHaveBeenCalledOnceWith('Images can be pulled by tag again', 'success');
  });

  it('locks the toggle while the save is on its way and unlocks it afterwards', () => {
    const inFlight = new Subject<object>();
    repoApi.updateRepoSettings.and.returnValue(inFlight as never);
    component.parentForm = parentForm(false);
    component.ngOnInit();
    component.digestOnlyPull = true;

    component.changeDigestOnlyPull();
    expect(component.isSaving).toBeTrue();

    inFlight.next({});
    inFlight.complete();
    expect(component.isSaving).toBeFalse();
  });

  it('puts the toggle back when the save fails', () => {
    repoApi.updateRepoSettings.and.returnValue(throwError(() => new Error('down')) as never);
    component.parentForm = parentForm(false);
    component.ngOnInit();
    component.digestOnlyPull = true;

    component.changeDigestOnlyPull();

    expect(component.digestOnlyPull).toBeFalse();
    expect(component.parentForm.get('digestOnlyPull').value).toBeFalse();
    expect(fetchCount).toBe(0);
  });
});
