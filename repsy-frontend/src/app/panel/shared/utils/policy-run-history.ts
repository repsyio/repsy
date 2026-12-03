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

import { Observable } from 'rxjs';

import { RetentionRunItem, RetentionRunVersionItem } from '../../../../generated/api';

/** How many runs the section lists, and how many deleted versions an open run shows. */
export const RUNS_PAGE_SIZE = 5;
export const RUN_VERSIONS_PAGE_SIZE = 50;

interface RunPage<T> {
  content?: T[];
}

/**
 * The "Recent runs" list of a policy section (RPS-2808): the retention policy and the Docker cleanup
 * policy share it, each with its own two list routes.
 */
export class PolicyRunHistory {
  runs: RetentionRunItem[] = [];
  openRunId?: string;
  versions: RetentionRunVersionItem[] = [];

  constructor(
    private readonly fetchRuns: (size: number) => Observable<RunPage<RetentionRunItem>>,
    private readonly fetchVersions: (runId: string, size: number) => Observable<RunPage<RetentionRunVersionItem>>,
  ) {}

  load(): void {
    this.fetchRuns(RUNS_PAGE_SIZE).subscribe({
      next: (page) => (this.runs = page.content ?? []),
      error: () => {},
    });
  }

  /** Opens a run and loads its deleted versions, or closes it when it is open. */
  toggle(run: RetentionRunItem): void {
    this.versions = [];
    if (this.openRunId === run.id) {
      this.openRunId = undefined;
      return;
    }

    this.openRunId = run.id;
    this.fetchVersions(run.id, RUN_VERSIONS_PAGE_SIZE).subscribe({
      next: (page) => (this.versions = page.content ?? []),
      error: () => {},
    });
  }
}
