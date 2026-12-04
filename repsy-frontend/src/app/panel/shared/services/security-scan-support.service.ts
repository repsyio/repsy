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

import { Injectable } from '@angular/core';
import { Observable, of } from 'rxjs';
import { catchError, map, shareReplay } from 'rxjs/operators';

import { SecurityScansApi } from '../../../../generated/api';
import { HIDDEN_SCAN_REPO_TYPES } from '../../../shared/constants/scan-repo-types';
import { toApiRepoType } from '../utils/repo-api-type';

@Injectable({
  providedIn: 'root',
})
export class SecurityScanSupportService {
  private readonly supportedRepoTypes$: Observable<Set<string>>;

  constructor(private readonly securityScansApi: SecurityScansApi) {
    this.supportedRepoTypes$ = this.securityScansApi.getSupportedRepoTypes().pipe(
      map(
        (response) =>
          new Set(
            (response ?? [])
              .map((repoType) => toApiRepoType(repoType) ?? repoType)
              .filter((repoType) => !HIDDEN_SCAN_REPO_TYPES.has(repoType)),
          ),
      ),
      catchError(() => of(new Set<string>())),
      shareReplay({ bufferSize: 1, refCount: false }),
    );
  }

  isSupported(repoType: string): Observable<boolean> {
    return this.supportedRepoTypes$.pipe(map((supported) => supported.has(toApiRepoType(repoType) ?? repoType)));
  }

  getSupportedRepoTypes(): Observable<Set<string>> {
    return this.supportedRepoTypes$;
  }
}
