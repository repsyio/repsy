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

import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { AuditEventItem, PagedModelAuditEventItem } from '../../../../../generated/api';
import { AuditLogService } from '../../services/audit-log.service';
import { ToastService } from '../toast/toast.service';
import { AuditLogComponent } from './audit-log.component';

function event(overrides: Partial<AuditEventItem> = {}): AuditEventItem {
  return {
    id: 'e1',
    createdAt: '2026-12-09T10:00:00Z',
    actorType: 'USER',
    actorName: 'admin',
    channel: 'PANEL',
    action: 'repo.create',
    targetType: 'REPO',
    targetName: 'libs',
    repoName: 'libs',
    outcome: 'SUCCESS',
    sourceIp: '10.0.0.1',
    details: { type: 'MAVEN' },
    ...overrides,
  } as AuditEventItem;
}

function paged(items: AuditEventItem[], totalPages = 1): PagedModelAuditEventItem {
  return { content: items, page: { size: 10, number: 0, totalElements: items.length, totalPages } };
}

describe('AuditLogComponent', () => {
  let service: jasmine.SpyObj<AuditLogService>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<AuditLogComponent>;
  let component: AuditLogComponent;

  function create(repoName?: string): void {
    fixture = TestBed.createComponent(AuditLogComponent);
    component = fixture.componentInstance;
    component.repoName = repoName;
    fixture.detectChanges();
  }

  function el(testId: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`) as HTMLElement | null;
  }

  function text(testId: string): string {
    return el(testId)?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  }

  beforeEach(() => {
    service = jasmine.createSpyObj<AuditLogService>('AuditLogService', ['fetchEvents', 'fetchExport']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    service.fetchEvents.and.returnValue(of(paged([event()])));

    TestBed.configureTestingModule({
      imports: [AuditLogComponent],
      providers: [
        { provide: AuditLogService, useValue: service },
        { provide: ToastService, useValue: toast },
      ],
    });
  });

  it('loads the last seven days of the instance on open', () => {
    const before = Date.now();
    create();

    const [filter, page, size, repoName] = service.fetchEvents.calls.mostRecent().args;
    const from = new Date(filter.from ?? '').getTime();
    expect(from).toBeGreaterThanOrEqual(before - 7 * 24 * 3600 * 1000 - 1000);
    expect(from).toBeLessThanOrEqual(Date.now() - 7 * 24 * 3600 * 1000 + 1000);
    expect([page, size, repoName]).toEqual([0, 10, undefined]);
  });

  it('shows the row with the action in words, the actor, the outcome and the repository', () => {
    create();

    expect(text('row-action')).toContain('Created repository libs');
    expect(text('row-actor')).toContain('admin');
    expect(text('row-outcome')).toBe('Success');
    expect(text('row-repo')).toContain('libs');
    expect(el('row-ip')).toBeNull();
  });

  it('heads the columns and links the audit log page of the docs', () => {
    create();

    expect(text('audit-log-header')).toContain('Outcome');
    expect(el('audit-log-docs')?.getAttribute('href')).toMatch(/\/getting-started\/audit-log\/$/);
  });

  it('leaves the repository out of a repository log', () => {
    create('libs');

    expect(service.fetchEvents.calls.mostRecent().args[3]).toBe('libs');
    expect(el('row-repo')).toBeNull();
  });

  it('names a token actor by its type', () => {
    service.fetchEvents.and.returnValue(of(paged([event({ actorType: 'DEPLOY_TOKEN', actorName: 'ci' })])));
    create();

    expect(text('row-actor')).toContain('ci');
    expect(text('row-actor')).toContain('deploy token');
  });

  it('expands a row to its details and collapses it again', () => {
    create();
    const row = fixture.nativeElement.querySelector('[data-testid="audit-log-row"] button') as HTMLButtonElement;

    row.click();
    fixture.detectChanges();
    expect(text('row-details')).toContain('{"type":"MAVEN"}');
    expect(text('row-details')).toContain('PANEL');
    expect(text('row-ip')).toBe('10.0.0.1');

    row.click();
    fixture.detectChanges();
    expect(el('row-details')).toBeNull();
  });

  it('sends the action group, the outcome, the actor and the text and starts again at the first page', () => {
    create();
    component.onPageChange(2);
    component.onActionChange('Sign-ins');
    component.onOutcomeChange('Denied');
    component.onActorSearch(' bob ');
    component.onQuerySearch('libs');

    const [filter, page] = service.fetchEvents.calls.mostRecent().args;
    expect(page).toBe(0);
    expect(filter.actions).toEqual(['auth.login', 'auth.logout', 'auth.token-refresh', 'auth.protocol-login']);
    expect(filter.outcome).toBe('DENIED');
    expect(filter.actorName).toBe('bob');
    expect(filter.q).toBe('libs');
  });

  it('waits for the custom dates before it loads, then sends both ends', () => {
    create();
    const calls = service.fetchEvents.calls.count();

    component.onRangePreset('Custom');
    expect(service.fetchEvents.calls.count()).toBe(calls);

    component.customFrom = '2026-12-01T00:00';
    component.customTo = '2026-12-02T00:00';
    component.onCustomRangeChange();

    const [filter] = service.fetchEvents.calls.mostRecent().args;
    expect(filter.from).toBe(new Date('2026-12-01T00:00').toISOString());
    expect(filter.to).toBe(new Date('2026-12-02T00:00').toISOString());
  });

  it('changes the page size', () => {
    create();
    component.onPageSizeChange('50 per page');

    expect(service.fetchEvents.calls.mostRecent().args[2]).toBe(50);
  });

  it('says so when no event matches', () => {
    service.fetchEvents.and.returnValue(of(paged([])));
    create();

    expect(text('audit-log-empty')).toContain('No events match these filters');
  });

  it('shows the error state and loads again on retry', () => {
    service.fetchEvents.and.returnValue(throwError(() => new HttpErrorResponse({ status: 500 })));
    create();
    expect(text('audit-log-error')).toContain("Couldn't load the audit log");

    service.fetchEvents.and.returnValue(of(paged([event()])));
    el('audit-log-retry')?.click();
    fixture.detectChanges();

    expect(el('audit-log-error')).toBeNull();
    expect(el('audit-log-list')).not.toBeNull();
  });

  it('exports with the active filters', () => {
    service.fetchExport.and.returnValue(of({ blob: new Blob(['a']), fileName: 'audit-events.csv' }));
    spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
    spyOn(URL, 'revokeObjectURL');
    create('libs');
    component.onOutcomeChange('Failed');

    component.onExport('csv');

    const [filter, format, repoName] = service.fetchExport.calls.mostRecent().args;
    expect(filter.outcome).toBe('FAILED');
    expect([format, repoName]).toEqual(['csv', 'libs']);
    expect(component.exporting).toBeNull();
  });

  it('toasts the problem detail of a refused export', () => {
    const body = JSON.stringify({ code: 'exportTooLarge', detail: 'Narrow the filters' });
    service.fetchExport.and.returnValue(throwError(() => new HttpErrorResponse({ status: 400, error: body })));
    create();

    component.onExport('csv');

    expect(toast.show).toHaveBeenCalledWith('Narrow the filters', 'error');
  });

  it('toasts a generic line when the export failure has no problem', () => {
    service.fetchExport.and.returnValue(throwError(() => new HttpErrorResponse({ status: 0 })));
    create();

    component.onExport('json');

    expect(toast.show).toHaveBeenCalledWith("Couldn't export the audit log", 'error');
  });
});
