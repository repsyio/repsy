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

import { TestBed } from '@angular/core/testing';
import { FormBuilder } from '@angular/forms';
import { of, throwError } from 'rxjs';

import { RetentionPolicyApi, RetentionPolicyItem } from '../../../../../../generated/api';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { permission } from '../../testing/protocol-service-spec-helpers';
import { RetentionPolicyComponent } from './retention-policy.component';

const DISABLED: RetentionPolicyItem = {
  enabled: false,
  cadence: 'WEEKLY',
  packageRegex: '.*',
  keepLastN: 10,
  keepDays: 30,
  prereleaseOnly: false,
};

const EMPTY_PAGE = { content: [], page: { size: 5, number: 0, totalElements: 0, totalPages: 0 } };

describe('RetentionPolicyComponent', () => {
  let api: jasmine.SpyObj<RetentionPolicyApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let component: RetentionPolicyComponent;

  beforeEach(() => {
    api = jasmine.createSpyObj<RetentionPolicyApi>('RetentionPolicyApi', [
      'getRetentionPolicy',
      'updateRetentionPolicy',
      'updateRetentionPolicyStatus',
      'previewRetentionPolicy',
      'runRetentionPolicy',
      'listRetentionRuns',
      'listRetentionRunVersions',
    ]);
    api.getRetentionPolicy.and.returnValue(of(DISABLED) as never);
    api.listRetentionRuns.and.returnValue(of(EMPTY_PAGE) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    component = new RetentionPolicyComponent(TestBed.inject(FormBuilder), api, toast);
    component.activeRepository = permission('npm-repo', { canManage: true });
    component.repoType = 'npm';
  });

  it('loads the policy and the runs of its repository, disabled by default', () => {
    component.ngOnInit();

    expect(api.getRetentionPolicy).toHaveBeenCalledOnceWith('npm-repo');
    expect(api.listRetentionRuns).toHaveBeenCalledOnceWith('npm-repo', 0, 5);
    expect(component.enabled).toBeFalse();
    expect(component.loading).toBeFalse();
    expect(component.form.getRawValue().keepDays).toBe(30);
  });

  it('enables the policy through the status route and shows the answer', () => {
    component.ngOnInit();
    api.updateRetentionPolicyStatus.and.returnValue(of({ ...DISABLED, enabled: true }) as never);

    component.onToggleChange(true);

    expect(api.updateRetentionPolicyStatus).toHaveBeenCalledOnceWith('npm-repo', { enabled: true });
    expect(component.enabled).toBeTrue();
    expect(toast.show).toHaveBeenCalledOnceWith('Retention policy enabled.', 'success');
  });

  it('keeps what the server has when the status change fails', () => {
    component.ngOnInit();
    api.updateRetentionPolicyStatus.and.returnValue(throwError(() => new Error('boom')));

    component.onToggleChange(true);

    expect(component.enabled).toBeFalse();
    expect(component.submitting).toBeFalse();
  });

  it('does not save a disabled policy', () => {
    component.ngOnInit();

    component.save();

    expect(api.updateRetentionPolicy).not.toHaveBeenCalled();
    expect(toast.show).toHaveBeenCalledOnceWith('Policy is disabled. Enable it before updating.', 'error');
  });

  it('saves the rules of an enabled policy', () => {
    api.getRetentionPolicy.and.returnValue(of({ ...DISABLED, enabled: true }) as never);
    api.updateRetentionPolicy.and.returnValue(of({ ...DISABLED, enabled: true, keepLastN: 5 }) as never);
    component.ngOnInit();
    component.editMode = true;
    component.form.patchValue({ keepLastN: 5, keepVersionRegex: '.*-lts', prereleaseOnly: true });

    component.save();

    expect(api.updateRetentionPolicy).toHaveBeenCalledOnceWith('npm-repo', {
      cadence: 'WEEKLY',
      packageRegex: '.*',
      keepVersionRegex: '.*-lts',
      keepLastN: 5,
      keepDays: 30,
      prereleaseOnly: true,
    });
    expect(component.editMode).toBeFalse();
  });

  it('previews the unsaved rules', () => {
    component.ngOnInit();
    const preview = {
      versionCount: 1,
      totalBytes: 2048,
      versions: [{ packageName: 'app', version: '1.0.0', createdAt: '2026-01-01T00:00:00Z', size: 2048 }],
    };
    api.previewRetentionPolicy.and.returnValue(of(preview) as never);
    component.form.patchValue({ keepLastN: 1 });

    component.onPreview();

    expect(api.previewRetentionPolicy).toHaveBeenCalledOnceWith('npm-repo', jasmine.objectContaining({ keepLastN: 1 }));
    expect(component.preview).toEqual(preview);
    expect(component.previewing).toBeFalse();
  });

  it('says the preview size is unknown, or a lower bound, when the format stores no size', () => {
    const item = (size?: number) => ({ packageName: 'app', version: '1.0.0', createdAt: '2026-01-01T00:00:00Z', size });

    component.preview = { versionCount: 2, totalBytes: 0, versions: [item(), item()] };
    expect(component.previewSizeText).toBe('size unknown');

    component.preview = { versionCount: 2, totalBytes: 2048, versions: [item(2048), item()] };
    expect(component.previewSizeText).toBe('at least 2 K');

    component.preview = { versionCount: 2, totalBytes: 3072, versions: [item(1024), item(2048)] };
    expect(component.previewSizeText).toBe('3 K');

    component.preview = { versionCount: 0, totalBytes: 0, versions: [] };
    expect(component.previewSizeText).toBe('0 B');
  });

  it('asks for a run and says when it starts', () => {
    component.ngOnInit();
    api.runRetentionPolicy.and.returnValue(of(undefined) as never);

    component.onRunNow();

    expect(api.runRetentionPolicy).toHaveBeenCalledOnceWith('npm-repo');
    expect(toast.show).toHaveBeenCalledOnceWith('The retention policy runs within a minute.', 'success');
  });

  it('opens and closes the versions of a run', () => {
    component.ngOnInit();
    const run = {
      id: 'run-1',
      manual: false,
      status: 'SUCCEEDED' as const,
      deletedVersions: 1,
      failedVersions: 0,
      freedBytes: 10,
      startedAt: '2026-01-01T00:00:00Z',
    };
    const versions = {
      ...EMPTY_PAGE,
      content: [{ packageName: 'app', version: '1.0.0', freedBytes: 10, deletedAt: '2026-01-01T00:00:01Z' }],
    };
    api.listRetentionRunVersions.and.returnValue(of(versions) as never);

    component.runHistory.toggle(run);
    expect(api.listRetentionRunVersions).toHaveBeenCalledOnceWith('npm-repo', 'run-1', 0, 50);
    expect(component.runHistory.versions).toHaveSize(1);

    component.runHistory.toggle(run);
    expect(component.runHistory.openRunId).toBeUndefined();
    expect(component.runHistory.versions).toEqual([]);
  });

  it('says in one line what the saved policy keeps', () => {
    component.ngOnInit();
    expect(component.statusText).toBe('Retention does not run');

    api.updateRetentionPolicyStatus.and.returnValue(
      of({ ...DISABLED, enabled: true, keepLastN: 1, keepDays: 0 }) as never,
    );
    component.onToggleChange(true);
    expect(component.statusText).toBe('Retention runs every week: keeps the newest 1 version of every package');

    api.updateRetentionPolicyStatus.and.returnValue(of({ ...DISABLED, enabled: true }) as never);
    component.onToggleChange(true);
    expect(component.statusText).toBe(
      'Retention runs every week: keeps the newest 10 versions of every package and anything younger than 30 days',
    );
  });

  it('says what deleting means for the formats where it matters', () => {
    component.repoType = 'cargo';
    expect(component.formatHint).toContain('Cargo.lock');

    component.repoType = 'pypi';
    expect(component.formatHint).toBeUndefined();
  });
});
