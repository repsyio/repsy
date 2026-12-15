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
import { of, throwError } from 'rxjs';

import { TeamsApi } from '../../../../../generated/api';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { ProfileService } from '../../profile/services/profile.service';
import { TeamsComponent } from './teams.component';

const PAGE = { size: 100, number: 0, totalElements: 1, totalPages: 1 };

describe('TeamsComponent', () => {
  let teamsApi: jasmine.SpyObj<TeamsApi>;
  let profile: jasmine.SpyObj<ProfileService>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<TeamsComponent>;

  function create(role: 'ADMIN' | 'USER'): void {
    profile.get.and.returnValue(of({ username: 'alice', role } as never));
    fixture = TestBed.createComponent(TeamsComponent);
    fixture.detectChanges();
  }

  function query(testId: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  beforeEach(() => {
    teamsApi = jasmine.createSpyObj<TeamsApi>('TeamsApi', ['listTeams', 'createTeam']);
    teamsApi.listTeams.and.returnValue(
      of({
        content: [{ slug: 'platform', name: 'Platform', description: 'Infra', createdAt: '2026-12-15T00:00:00Z' }],
        page: PAGE,
      }) as never,
    );
    profile = jasmine.createSpyObj<ProfileService>('ProfileService', ['get']);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    TestBed.configureTestingModule({
      imports: [TeamsComponent],
      providers: [
        provideRouter([]),
        { provide: TeamsApi, useValue: teamsApi },
        { provide: ProfileService, useValue: profile },
        { provide: ToastService, useValue: toast },
      ],
    });
  });

  it('lists the teams with a link to each', async () => {
    create('USER');
    await fixture.whenStable();
    fixture.detectChanges();

    const row = query('team-row') as HTMLAnchorElement;
    expect(row.textContent).toContain('Platform');
    expect(row.getAttribute('href')).toBe('/users/teams/platform');
  });

  it('offers the creation to an admin only', () => {
    create('USER');
    expect(query('team-create-open')).toBeNull();

    profile.get.and.returnValue(of({ username: 'root', role: 'ADMIN' } as never));
    fixture = TestBed.createComponent(TeamsComponent);
    fixture.detectChanges();
    expect(query('team-create-open')).not.toBeNull();
  });

  it('creates a team from the trimmed form and lists the teams again', async () => {
    create('ADMIN');
    teamsApi.createTeam.and.returnValue(of({ slug: 'qa', name: 'QA', memberCount: 0, repoCount: 0 } as never));
    const component = fixture.componentInstance;

    component.onOpenCreate();
    component.name = '  QA ';
    component.description = ' ';
    component.onCreate();
    await fixture.whenStable();

    expect(teamsApi.createTeam).toHaveBeenCalledWith({ name: 'QA', description: null });
    expect(toast.show).toHaveBeenCalledWith('Team QA created', 'success');
    expect(component.isCreateOpen).toBeFalse();
    expect(teamsApi.listTeams).toHaveBeenCalledTimes(2);
  });

  it('keeps the modal open when the creation fails', async () => {
    create('ADMIN');
    teamsApi.createTeam.and.returnValue(throwError(() => new Error('teamExists')));
    const component = fixture.componentInstance;

    component.onOpenCreate();
    component.name = 'QA';
    component.onCreate();
    await fixture.whenStable();

    expect(component.isCreateOpen).toBeTrue();
    expect(component.isSaving).toBeFalse();
  });

  it('creates nothing without a name', () => {
    create('ADMIN');
    fixture.componentInstance.name = '  ';
    fixture.componentInstance.onCreate();

    expect(teamsApi.createTeam).not.toHaveBeenCalled();
  });
});
