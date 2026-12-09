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

import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of } from 'rxjs';

import { AuditLogService } from '../../../../shared/services/audit-log.service';
import { RepoAuditLogComponent } from './repo-audit-log.component';

describe('RepoAuditLogComponent', () => {
  let service: jasmine.SpyObj<AuditLogService>;
  let fixture: ComponentFixture<RepoAuditLogComponent>;

  beforeEach(() => {
    service = jasmine.createSpyObj<AuditLogService>('AuditLogService', ['fetchEvents', 'fetchExport']);
    service.fetchEvents.and.returnValue(
      of({ content: [], page: { size: 10, number: 0, totalElements: 0, totalPages: 0 } }),
    );
    TestBed.configureTestingModule({
      imports: [RepoAuditLogComponent],
      providers: [{ provide: AuditLogService, useValue: service }],
    });
    fixture = TestBed.createComponent(RepoAuditLogComponent);
    fixture.componentRef.setInput('repoName', 'libs');
    fixture.detectChanges();
  });

  it('loads nothing until the card is opened, then the repository events', () => {
    expect(service.fetchEvents).not.toHaveBeenCalled();

    (fixture.nativeElement.querySelector('[data-testid="settings-audit-log-toggle"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(service.fetchEvents.calls.mostRecent().args[3]).toBe('libs');
  });
});
