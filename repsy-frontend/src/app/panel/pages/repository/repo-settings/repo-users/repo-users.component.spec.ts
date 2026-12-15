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

import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';

import { RepoUsersApi } from '../../../../../../generated/api';
import { RepoUsersComponent } from './repo-users.component';

describe('RepoUsersComponent', () => {
  let api: jasmine.SpyObj<RepoUsersApi>;
  let fixture: ComponentFixture<RepoUsersComponent>;

  beforeEach(() => {
    api = jasmine.createSpyObj<RepoUsersApi>('RepoUsersApi', ['listRepoUsers']);
    api.listRepoUsers.and.returnValue(
      of({
        content: [
          {
            username: 'alice',
            role: 'USER',
            canRead: true,
            canWrite: true,
            canManage: true,
            createdAt: '',
            permissionSource: 'TEAM',
            team: 'platform',
          },
          {
            username: 'bob',
            role: 'USER',
            canRead: true,
            canWrite: true,
            canManage: false,
            createdAt: '',
            permissionSource: 'DIRECT',
          },
        ],
        page: { size: 100, number: 0, totalElements: 2, totalPages: 1 },
      }) as never,
    );
    TestBed.configureTestingModule({
      imports: [RepoUsersComponent],
      providers: [provideRouter([]), { provide: RepoUsersApi, useValue: api }],
    });
    fixture = TestBed.createComponent(RepoUsersComponent);
    fixture.componentRef.setInput('repoName', 'libs');
    fixture.detectChanges();
  });

  it('loads nothing until opened, then every user with the source of the permission', async () => {
    expect(api.listRepoUsers).not.toHaveBeenCalled();

    (fixture.nativeElement.querySelector('[data-testid="settings-users-toggle"]') as HTMLButtonElement).click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(api.listRepoUsers.calls.mostRecent().args[0]).toBe('libs');
    const rows = fixture.nativeElement.querySelectorAll('[data-testid="repo-user-row"]') as NodeListOf<HTMLElement>;
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Manage');
    expect(rows[0].querySelector('a')?.getAttribute('href')).toBe('/users/teams/platform');
    expect(rows[1].textContent).toContain('Write');
    expect(rows[1].textContent).toContain('Direct (user)');
  });
});
