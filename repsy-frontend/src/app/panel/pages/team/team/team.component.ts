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

import { NgOptimizedImage } from '@angular/common';
import { HttpContext } from '@angular/common/http';
import { Component, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import {
  ReposApi,
  TeamInfo,
  TeamMemberItem,
  TeamPermission,
  TeamRepoItem,
  TeamsApi,
  UsersApi,
} from '../../../../../generated/api';
import { SILENT_ERROR } from '../../../../shared/interceptors/error-handler.interceptor';
import { DangerModalService } from '../../../shared/components/modals/danger-modal/danger-modal.service';
import { SelectorComponent } from '../../../shared/components/selector/selector.component';
import { SuggestInputComponent, SuggestOption } from '../../../shared/components/suggest-input/suggest-input.component';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { ProfileService } from '../../profile/services/profile.service';
import { IGNORE_FAILURE, TEAM_PAGE_SIZE } from '../teams/teams.component';

/** How many suggestions a field lists (RPS-2911). */
const SUGGESTION_COUNT = 10;

/** A failed lookup of suggestions only empties the list: no error toast while the admin types. */
const silent = (): HttpContext => new HttpContext().set(SILENT_ERROR, true);

/** One team of the instance (RPS-2877): its members and its repository grants; an ADMIN changes both. */
/** The order of the team permissions, lowest first. */
const RANK: Record<TeamPermission, number> = { READ: 1, WRITE: 2, MANAGE: 3 };

@Component({
  selector: 'app-team',
  imports: [FormsModule, RouterLink, NgOptimizedImage, SelectorComponent, SuggestInputComponent],
  templateUrl: './team.component.html',
})
export class TeamComponent implements OnInit {
  readonly permissions: TeamPermission[] = ['READ', 'WRITE', 'MANAGE'];
  /** The choices of the All repositories row: NONE takes the team's permission on every repository away. */
  readonly allReposOptions: (TeamPermission | 'NONE')[] = ['NONE', 'READ', 'WRITE', 'MANAGE'];
  readonly canManage = signal(false);
  readonly teamSlug: string;
  team: TeamInfo | null = null;
  members: TeamMemberItem[] = [];
  repos: TeamRepoItem[] = [];
  newMember = '';
  newRepo = '';
  newPermission: TeamPermission = 'MANAGE';

  /** Users of the instance whose username contains what is typed (RPS-2911). */
  readonly searchUsers = (q: string): Promise<SuggestOption[]> =>
    firstValueFrom(
      this.usersApi.listUsers(q || undefined, 0, SUGGESTION_COUNT, undefined, 'body', false, { context: silent() }),
    ).then((page) => (page.content ?? []).map((user) => ({ value: user.username, hint: user.role.toLowerCase() })));

  /** Repositories of the instance whose name contains what is typed (RPS-2911). */
  readonly searchRepos = (q: string): Promise<SuggestOption[]> =>
    firstValueFrom(
      this.reposApi.listRepos(undefined, q || undefined, 0, SUGGESTION_COUNT, undefined, 'body', false, {
        context: silent(),
      }),
    ).then((page) => (page.content ?? []).map((repo) => ({ value: repo.name, hint: repo.type?.toLowerCase() })));

  constructor(
    route: ActivatedRoute,
    private readonly teamsApi: TeamsApi,
    private readonly usersApi: UsersApi,
    private readonly reposApi: ReposApi,
    private readonly profileService: ProfileService,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
    private readonly router: Router,
  ) {
    this.teamSlug = route.snapshot.paramMap.get('teamSlug') ?? '';
  }

  /**
   * The All repositories permission when it is higher than {@code permission}, the one the members really have
   * (RPS-2917); null when the single grant counts.
   */
  raisedBy(permission: TeamPermission): TeamPermission | null {
    const all = this.team?.allReposPermission;
    return all && RANK[all] > RANK[permission] ? all : null;
  }

  /** Whether a grant of {@code permission} would change nothing, All repositories giving as much (RPS-2917). */
  hasNoEffect(permission: TeamPermission): boolean {
    const all = this.team?.allReposPermission;
    return !!all && RANK[all] >= RANK[permission];
  }

  get memberNames(): string[] {
    return this.members.map((member) => member.username);
  }

  get repoNames(): string[] {
    return this.repos.map((repo) => repo.repoName);
  }

  ngOnInit(): void {
    this.profileService.get().subscribe({
      next: (profile) => this.canManage.set(profile.role === 'ADMIN'),
      error: () => this.canManage.set(false),
    });
    this.loadTeam();
  }

  loadTeam(): void {
    firstValueFrom(this.teamsApi.getTeam(this.teamSlug))
      .then((team) => (this.team = team))
      .catch(IGNORE_FAILURE);
    firstValueFrom(this.teamsApi.listTeamMembers(this.teamSlug, 0, TEAM_PAGE_SIZE))
      .then((page) => (this.members = page.content ?? []))
      .catch(IGNORE_FAILURE);
    firstValueFrom(this.teamsApi.listTeamRepos(this.teamSlug, 0, TEAM_PAGE_SIZE))
      .then((page) => (this.repos = page.content ?? []))
      .catch(IGNORE_FAILURE);
  }

  onAddMember(): void {
    const username = this.newMember.trim();
    if (!username) {
      return;
    }
    firstValueFrom(this.teamsApi.addTeamMember(this.teamSlug, username))
      .then(() => {
        this.toastService.show(`${username} added to the team`, 'success');
        this.newMember = '';
        this.loadTeam();
      })
      .catch(IGNORE_FAILURE);
  }

  onRemoveMember(member: TeamMemberItem): void {
    this.dangerModalService.show(`Remove ${member.username} from the team?`, 'Remove', () => {
      firstValueFrom(this.teamsApi.removeTeamMember(this.teamSlug, member.username))
        .then(() => {
          this.toastService.show(`${member.username} removed from the team`, 'success');
          this.loadTeam();
        })
        .catch(IGNORE_FAILURE);
    });
  }

  onGrant(repoName: string, permission: TeamPermission): void {
    if (!repoName) {
      return;
    }
    firstValueFrom(this.teamsApi.grantTeamRepo(this.teamSlug, repoName, { permission }))
      .then(() => {
        this.toastService.show(`${repoName}: ${permission}`, 'success');
        this.newRepo = '';
        this.loadTeam();
      })
      .catch(IGNORE_FAILURE);
  }

  /**
   * Sets the team's permission on every repository, those created later included (RPS-2916), or takes it away
   * with NONE.
   */
  onSetAllRepos(choice: TeamPermission | 'NONE'): void {
    if (choice === (this.team?.allReposPermission ?? 'NONE')) {
      return;
    }
    const request =
      choice === 'NONE'
        ? firstValueFrom(this.teamsApi.revokeTeamAllRepos(this.teamSlug))
        : firstValueFrom(this.teamsApi.grantTeamAllRepos(this.teamSlug, { permission: choice }));
    request
      .then(() => {
        this.toastService.show(`All repositories: ${choice}`, 'success');
        this.loadTeam();
      })
      .catch(IGNORE_FAILURE);
  }

  onRevoke(repo: TeamRepoItem): void {
    this.dangerModalService.show(`Revoke the team's access to ${repo.repoName}?`, 'Revoke', () => {
      firstValueFrom(this.teamsApi.revokeTeamRepo(this.teamSlug, repo.repoName))
        .then(() => {
          this.toastService.show(`${repo.repoName} revoked`, 'success');
          this.loadTeam();
        })
        .catch(IGNORE_FAILURE);
    });
  }

  onDeleteTeam(): void {
    this.dangerModalService.show(`Delete the team ${this.team?.name ?? this.teamSlug}?`, 'Delete', () => {
      firstValueFrom(this.teamsApi.deleteTeam(this.teamSlug))
        .then(() => {
          this.toastService.show('Team deleted', 'success');
          void this.router.navigate(['/users/teams']);
        })
        .catch(IGNORE_FAILURE);
    });
  }
}
