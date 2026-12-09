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

import { HttpContext, HttpResponse } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { map, Observable } from 'rxjs';

import {
  AuditAction,
  AuditActorType,
  AuditEventsApi,
  AuditOutcome,
  PagedModelAuditEventItem,
} from '../../../../generated/api';
import { SILENT_ERROR } from '../../../shared/interceptors/error-handler.interceptor';

/** The filters of an audit log list or export (RPS-2849). An absent filter matches every event. */
export interface AuditLogFilter {
  q?: string;
  actions?: AuditAction[];
  actorName?: string;
  actorType?: AuditActorType;
  outcome?: AuditOutcome;
  /** ISO instant, inclusive. */
  from?: string;
  /** ISO instant, exclusive. */
  to?: string;
}

export type AuditExportFormat = 'csv' | 'json';

/** An export, ready to save. */
export interface AuditExportFile {
  blob: Blob;
  fileName: string;
}

const MEDIA_TYPES: Record<AuditExportFormat, 'text/csv' | 'application/json'> = {
  csv: 'text/csv',
  json: 'application/json',
};

/**
 * The audit log of the instance, or of one repository when `repoName` is given (RPS-2848 API). The calls are silent:
 * the component shows the failure in its own error state.
 */
@Injectable({ providedIn: 'root' })
export class AuditLogService {
  constructor(private readonly auditEventsApi: AuditEventsApi) {}

  fetchEvents(
    filter: AuditLogFilter,
    page: number,
    size: number,
    repoName?: string,
  ): Observable<PagedModelAuditEventItem> {
    const options = { context: silent() };

    return repoName
      ? this.auditEventsApi.listRepoAuditEvents(
          repoName,
          filter.actions,
          filter.actorName,
          filter.actorType,
          filter.outcome,
          filter.from,
          filter.to,
          filter.q,
          page,
          size,
          undefined,
          'body',
          false,
          options,
        )
      : this.auditEventsApi.listAuditEvents(
          filter.actions,
          filter.actorName,
          filter.actorType,
          filter.outcome,
          filter.from,
          filter.to,
          undefined,
          filter.q,
          page,
          size,
          undefined,
          'body',
          false,
          options,
        );
  }

  fetchExport(filter: AuditLogFilter, format: AuditExportFormat, repoName?: string): Observable<AuditExportFile> {
    const options = { context: silent(), httpHeaderAccept: MEDIA_TYPES[format] };
    const response$: Observable<HttpResponse<unknown>> = repoName
      ? this.auditEventsApi.exportRepoAuditEvents(
          repoName,
          format,
          filter.actions,
          filter.actorName,
          filter.actorType,
          filter.outcome,
          filter.from,
          filter.to,
          filter.q,
          'response',
          false,
          options,
        )
      : this.auditEventsApi.exportAuditEvents(
          format,
          filter.actions,
          filter.actorName,
          filter.actorType,
          filter.outcome,
          filter.from,
          filter.to,
          undefined,
          filter.q,
          'response',
          false,
          options,
        );

    return response$.pipe(map((response) => toFile(response, format)));
  }
}

function silent(): HttpContext {
  return new HttpContext().set(SILENT_ERROR, true);
}

/** The CSV arrives as text, the JSON as the parsed array; both are saved as the server wrote them. */
function toFile(response: HttpResponse<unknown>, format: AuditExportFormat): AuditExportFile {
  const body = response.body;
  const text = typeof body === 'string' ? body : JSON.stringify(body ?? [], null, 2);

  return {
    blob: new Blob([text], { type: MEDIA_TYPES[format] }),
    fileName: fileNameOf(response.headers.get('Content-Disposition')) ?? `audit-events.${format}`,
  };
}

function fileNameOf(disposition: string | null): string | undefined {
  const match = /filename="?([^";]+)"?/.exec(disposition ?? '');

  return match?.[1];
}
