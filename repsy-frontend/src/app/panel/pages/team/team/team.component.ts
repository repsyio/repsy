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
import { Component, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { TeamInfo, TeamMemberItem, TeamPermission, TeamRepoItem, TeamsApi } from '../../../../../generated/api';
import { DangerModalService } from '../../../shared/components/modals/danger-modal/danger-modal.service';
import { SelectorComponent } from '../../../shared/components/selector/selector.component';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { ProfileService } from '../../profile/services/profile.service';
import { IGNORE_FAILURE, TEAM_PAGE_SIZE } from '../teams/teams.component';

/** One team of the instance (RPS-2877): its members and its repository grants; an ADMIN changes both. */
@Component({
  selector: 'app-team',
  imports: [FormsModule, RouterLink, NgOptimizedImage, SelectorComponent],
  templateUrl: './team.component.html',
})
export class TeamComponent implements OnInit {
  readonly permissions: TeamPermission[] = ['READ', 'WRITE', 'MANAGE'];
  readonly canManage = signal(false);
  readonly teamSlug: string;
  team: TeamInfo | null = null;
  members: TeamMemberItem[] = [];
  repos: TeamRepoItem[] = [];
  newMember = '';
  newRepo = '';
  newPermission: TeamPermission = 'MANAGE';

  constructor(
    route: ActivatedRoute,
    private readonly teamsApi: TeamsApi,
    private readonly profileService: ProfileService,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
    private readonly router: Router,
  ) {
    this.teamSlug = route.snapshot.paramMap.get('teamSlug') ?? '';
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
