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
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { of } from 'rxjs';

import { ReposApi, TeamsApi, UsersApi } from '../../../../../generated/api';
import { DangerModalService } from '../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { ProfileService } from '../../profile/services/profile.service';
import { TeamComponent } from './team.component';

const PAGE = { size: 100, number: 0, totalElements: 1, totalPages: 1 };

describe('TeamComponent', () => {
  let teamsApi: jasmine.SpyObj<TeamsApi>;
  let profile: jasmine.SpyObj<ProfileService>;
  let danger: jasmine.SpyObj<DangerModalService>;
  let usersApi: jasmine.SpyObj<UsersApi>;
  let reposApi: jasmine.SpyObj<ReposApi>;
  let fixture: ComponentFixture<TeamComponent>;

  function query(testId: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  async function create(role: 'ADMIN' | 'USER'): Promise<void> {
    profile.get.and.returnValue(of({ username: 'alice', role } as never));
    fixture = TestBed.createComponent(TeamComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  beforeEach(() => {
    teamsApi = jasmine.createSpyObj<TeamsApi>('TeamsApi', [
      'getTeam',
      'listTeamMembers',
      'listTeamRepos',
      'addTeamMember',
      'removeTeamMember',
      'grantTeamRepo',
      'revokeTeamRepo',
      'deleteTeam',
      'grantTeamAllRepos',
      'revokeTeamAllRepos',
    ]);
    teamsApi.grantTeamAllRepos.and.returnValue(of({ slug: 'platform', allReposPermission: 'MANAGE' }) as never);
    teamsApi.revokeTeamAllRepos.and.returnValue(of(undefined) as never);
    teamsApi.getTeam.and.returnValue(
      of({ slug: 'platform', name: 'Platform', memberCount: 1, repoCount: 1, createdAt: '' }) as never,
    );
    teamsApi.listTeamMembers.and.returnValue(of({ content: [{ username: 'bob', addedAt: '' }], page: PAGE }) as never);
    teamsApi.listTeamRepos.and.returnValue(
      of({ content: [{ repoName: 'libs', permission: 'MANAGE', grantedAt: '' }], page: PAGE }) as never,
    );
    teamsApi.addTeamMember.and.returnValue(of({ username: 'carol', addedAt: '' }) as never);
    teamsApi.removeTeamMember.and.returnValue(of(undefined) as never);
    teamsApi.grantTeamRepo.and.returnValue(of({ repoName: 'apps', permission: 'WRITE', grantedAt: '' }) as never);
    teamsApi.revokeTeamRepo.and.returnValue(of(undefined) as never);
    teamsApi.deleteTeam.and.returnValue(of(undefined) as never);
    usersApi = jasmine.createSpyObj<UsersApi>('UsersApi', ['listUsers']);
    usersApi.listUsers.and.returnValue(of({ content: [{ username: 'carol', role: 'ADMIN' }], page: PAGE }) as never);
    reposApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['listRepos']);
    reposApi.listRepos.and.returnValue(of({ content: [{ name: 'apps', type: 'NPM' }], page: PAGE }) as never);
    profile = jasmine.createSpyObj<ProfileService>('ProfileService', ['get']);
    danger = jasmine.createSpyObj<DangerModalService>('DangerModalService', ['show']);
    danger.show.and.callFake((_title: string, _action: string, call: () => void) => call());
    TestBed.configureTestingModule({
      imports: [TeamComponent],
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { paramMap: convertToParamMap({ teamSlug: 'platform' }) } } },
        { provide: TeamsApi, useValue: teamsApi },
        { provide: UsersApi, useValue: usersApi },
        { provide: ReposApi, useValue: reposApi },
        { provide: ProfileService, useValue: profile },
        { provide: DangerModalService, useValue: danger },
        { provide: ToastService, useValue: jasmine.createSpyObj<ToastService>('ToastService', ['show']) },
      ],
    });
  });

  it('shows the team, its members and its repositories, read-only for a user', async () => {
    await create('USER');

    expect(query('team-title')?.textContent).toContain('Platform');
    expect(query('team-member-row')?.textContent).toContain('bob');
    expect(query('team-repo-row')?.textContent).toContain('libs');
    expect(query('team-repo-row')?.textContent).toContain('manage');
    expect(query('team-delete')).toBeNull();
    expect(query('team-member-add')).toBeNull();
    expect(query('team-repo-grant')).toBeNull();
  });

  it('lets an admin add and remove members', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    component.newMember = ' carol ';
    component.onAddMember();
    component.onRemoveMember({ username: 'bob', addedAt: '' });
    await fixture.whenStable();

    expect(teamsApi.addTeamMember).toHaveBeenCalledWith('platform', 'carol');
    expect(teamsApi.removeTeamMember).toHaveBeenCalledWith('platform', 'bob');
  });

  it('lets an admin grant, change and revoke a repository', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    component.onGrant('apps', 'WRITE');
    component.onRevoke({ repoName: 'libs', permission: 'MANAGE', grantedAt: '' });
    component.onGrant('', 'READ');
    await fixture.whenStable();

    expect(teamsApi.grantTeamRepo).toHaveBeenCalledOnceWith('platform', 'apps', { permission: 'WRITE' });
    expect(teamsApi.revokeTeamRepo).toHaveBeenCalledWith('platform', 'libs');
  });

  // RPS-2916: one permission on every repository, those created later included.
  it('lets an admin set and take away a permission on every repository', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    component.onSetAllRepos('MANAGE');
    await fixture.whenStable();
    expect(teamsApi.grantTeamAllRepos).toHaveBeenCalledOnceWith('platform', { permission: 'MANAGE' });

    component.team = { ...component.team!, allReposPermission: 'MANAGE' };
    component.onSetAllRepos('MANAGE');
    component.onSetAllRepos('NONE');
    await fixture.whenStable();
    expect(teamsApi.grantTeamAllRepos).toHaveBeenCalledTimes(1);
    expect(teamsApi.revokeTeamAllRepos).toHaveBeenCalledOnceWith('platform');
  });

  // RPS-2917: a grant below the permission on every repository changes nothing; the page says so.
  it('names the higher permission on every repository and the grants it overrides', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;
    component.team = { ...component.team!, allReposPermission: 'WRITE' };

    expect(component.raisedBy('READ')).toBe('WRITE');
    expect(component.raisedBy('WRITE')).toBeNull();
    expect(component.hasNoEffect('WRITE')).toBeTrue();
    expect(component.hasNoEffect('MANAGE')).toBeFalse();

    component.team = { ...component.team, allReposPermission: undefined };
    expect(component.raisedBy('READ')).toBeNull();
    expect(component.hasNoEffect('READ')).toBeFalse();
  });

  it('goes back to the teams after deleting the team', async () => {
    await create('ADMIN');
    const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);

    fixture.componentInstance.onDeleteTeam();
    await fixture.whenStable();

    expect(teamsApi.deleteTeam).toHaveBeenCalledWith('platform');
    expect(navigate).toHaveBeenCalledWith(['/users/teams']);
  });

  it('suggests the users of the instance with their role (RPS-2911)', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    const options = await component.searchUsers('ca');

    expect(usersApi.listUsers.calls.mostRecent().args.slice(0, 3)).toEqual(['ca', 0, 10]);
    expect(options).toEqual([{ value: 'carol', hint: 'admin' }]);
  });

  it('suggests the repositories of the instance with their type (RPS-2911)', async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    const options = await component.searchRepos('');

    expect(reposApi.listRepos.calls.mostRecent().args.slice(0, 4)).toEqual([undefined, undefined, 0, 10]);
    expect(options).toEqual([{ value: 'apps', hint: 'npm' }]);
  });

  it("leaves the team's own members and repositories out of the suggestions (RPS-2911)", async () => {
    await create('ADMIN');
    const component = fixture.componentInstance;

    expect(component.memberNames).toEqual(['bob']);
    expect(component.repoNames).toEqual(['libs']);
  });
});
