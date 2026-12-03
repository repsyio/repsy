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

import { of, throwError } from 'rxjs';

import { RetentionRunItem, RetentionRunVersionItem } from '../../../../generated/api';
import { PolicyRunHistory, RUN_VERSIONS_PAGE_SIZE, RUNS_PAGE_SIZE } from './policy-run-history';

describe('PolicyRunHistory', () => {
  const run = { id: 'run-1' } as RetentionRunItem;
  const version = { packageName: 'app', version: '1.0.0' } as RetentionRunVersionItem;

  it('loads one page of runs', () => {
    const fetchRuns = jasmine.createSpy('fetchRuns').and.returnValue(of({ content: [run] }));
    const history = new PolicyRunHistory(fetchRuns, () => of({}));

    history.load();

    expect(fetchRuns).toHaveBeenCalledOnceWith(RUNS_PAGE_SIZE);
    expect(history.runs).toEqual([run]);
  });

  it('treats a page without content as no runs', () => {
    const history = new PolicyRunHistory(
      () => of({}),
      () => of({}),
    );
    history.runs = [run];

    history.load();

    expect(history.runs).toEqual([]);
  });

  it('keeps the runs it has when loading fails', () => {
    const history = new PolicyRunHistory(
      () => throwError(() => new Error('down')),
      () => of({}),
    );
    history.runs = [run];

    history.load();

    expect(history.runs).toEqual([run]);
  });

  it('opens a run with its versions and closes it again', () => {
    const fetchVersions = jasmine.createSpy('fetchVersions').and.returnValue(of({ content: [version] }));
    const history = new PolicyRunHistory(() => of({}), fetchVersions);

    history.toggle(run);
    expect(fetchVersions).toHaveBeenCalledOnceWith('run-1', RUN_VERSIONS_PAGE_SIZE);
    expect(history.openRunId).toBe('run-1');
    expect(history.versions).toEqual([version]);

    history.toggle(run);
    expect(history.openRunId).toBeUndefined();
    expect(history.versions).toEqual([]);
  });

  it('shows no versions when they cannot be loaded', () => {
    const history = new PolicyRunHistory(
      () => of({}),
      () => throwError(() => new Error('down')),
    );

    history.toggle(run);

    expect(history.openRunId).toBe('run-1');
    expect(history.versions).toEqual([]);
  });
});
