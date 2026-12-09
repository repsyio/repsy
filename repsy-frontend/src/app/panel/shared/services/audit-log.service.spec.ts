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

import { HttpHeaders, HttpResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom, of } from 'rxjs';

import { AuditEventsApi } from '../../../../generated/api';
import { SILENT_ERROR } from '../../../shared/interceptors/error-handler.interceptor';
import { AuditLogService } from './audit-log.service';

describe('AuditLogService', () => {
  let api: jasmine.SpyObj<AuditEventsApi>;
  let service: AuditLogService;

  beforeEach(() => {
    api = jasmine.createSpyObj<AuditEventsApi>('AuditEventsApi', [
      'listAuditEvents',
      'listRepoAuditEvents',
      'exportAuditEvents',
      'exportRepoAuditEvents',
    ]);
    TestBed.configureTestingModule({ providers: [{ provide: AuditEventsApi, useValue: api }] });
    service = TestBed.inject(AuditLogService);
  });

  it('lists the instance events silently with the filters', () => {
    api.listAuditEvents.and.returnValue(of({ content: [] }) as never);

    service.fetchEvents({ q: 'libs', outcome: 'DENIED', from: 'f' }, 1, 25).subscribe();

    const args = api.listAuditEvents.calls.mostRecent().args;
    expect(args.slice(0, 10)).toEqual([
      undefined,
      undefined,
      undefined,
      'DENIED',
      'f',
      undefined,
      undefined,
      'libs',
      1,
      25,
    ]);
    expect((args[13] as { context: { get: (t: unknown) => boolean } }).context.get(SILENT_ERROR)).toBeTrue();
  });

  it('lists the events of one repository', () => {
    api.listRepoAuditEvents.and.returnValue(of({ content: [] }) as never);

    service.fetchEvents({ actorName: 'bob' }, 0, 10, 'libs').subscribe();

    const args = api.listRepoAuditEvents.calls.mostRecent().args;
    expect(args.slice(0, 3)).toEqual(['libs', undefined, 'bob']);
  });

  it('saves a CSV export under the server file name', async () => {
    const headers = new HttpHeaders({ 'Content-Disposition': 'attachment; filename="audit-events-x.csv"' });
    api.exportAuditEvents.and.returnValue(of(new HttpResponse({ body: 'a,b\n', headers })) as never);

    const file = await firstValueFrom(service.fetchExport({}, 'csv'));

    expect(file.fileName).toBe('audit-events-x.csv');
    expect(await file.blob.text()).toBe('a,b\n');
    expect(api.exportAuditEvents.calls.mostRecent().args[0]).toBe('csv');
  });

  it('writes a parsed JSON export back as text and names it when the server does not', async () => {
    api.exportRepoAuditEvents.and.returnValue(of(new HttpResponse({ body: [{ id: 'e1' }] })) as never);

    const file = await firstValueFrom(service.fetchExport({}, 'json', 'libs'));

    expect(file.fileName).toBe('audit-events.json');
    expect(JSON.parse(await file.blob.text())).toEqual([{ id: 'e1' }]);
    expect(api.exportRepoAuditEvents.calls.mostRecent().args.slice(0, 2)).toEqual(['libs', 'json']);
  });
});
