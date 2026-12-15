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

import { Component, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { TeamItem, TeamsApi } from '../../../../../generated/api';
import { idFactory } from '../../../../shared/utils/unique-id';
import { EmptyListComponent } from '../../../shared/components/empty-list/empty-list.component';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { DialogDirective } from '../../../shared/directives/dialog.directive';
import { ProfileService } from '../../profile/services/profile.service';

/** The largest page the API serves; an instance with more teams shows the first ones by name. */
export const TEAM_PAGE_SIZE = 100;

/** The error interceptor has shown the failure already; the page only stops waiting. */
export const IGNORE_FAILURE = (): void => undefined;

/**
 * The teams of the instance (RPS-2877, the OS counterpart of Repsy Cloud's organization teams): every user reads
 * them, an ADMIN creates them in a modal.
 */
@Component({
  selector: 'app-teams',
  imports: [FormsModule, RouterLink, DialogDirective, EmptyListComponent],
  templateUrl: './teams.component.html',
  styleUrl: './teams.component.css',
})
export class TeamsComponent implements OnInit {
  readonly id = idFactory('team-create');
  readonly canManage = signal(false);
  teams: TeamItem[] = [];
  name = '';
  description = '';
  isCreateOpen = false;
  isSaving = false;

  constructor(
    private readonly teamsApi: TeamsApi,
    private readonly profileService: ProfileService,
    private readonly toastService: ToastService,
  ) {}

  ngOnInit(): void {
    this.profileService.get().subscribe({
      next: (profile) => this.canManage.set(profile.role === 'ADMIN'),
      error: () => this.canManage.set(false),
    });
    this.loadTeams();
  }

  loadTeams(): void {
    firstValueFrom(this.teamsApi.listTeams(0, TEAM_PAGE_SIZE))
      .then((page) => (this.teams = page.content ?? []))
      .catch(IGNORE_FAILURE);
  }

  onOpenCreate(): void {
    this.name = '';
    this.description = '';
    this.isCreateOpen = true;
  }

  onCloseCreate(): void {
    if (!this.isSaving) {
      this.isCreateOpen = false;
    }
  }

  onCreate(): void {
    if (!this.name.trim()) {
      return;
    }
    this.isSaving = true;
    firstValueFrom(this.teamsApi.createTeam({ name: this.name.trim(), description: this.description.trim() || null }))
      .then((team) => {
        this.toastService.show(`Team ${team.name} created`, 'success');
        this.isCreateOpen = false;
        this.loadTeams();
      })
      .catch(IGNORE_FAILURE)
      .finally(() => (this.isSaving = false));
  }
}
