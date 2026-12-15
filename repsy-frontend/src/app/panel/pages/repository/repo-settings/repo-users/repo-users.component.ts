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

import { Component, Input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { RepoUserListItem, RepoUsersApi } from '../../../../../../generated/api';

/** The largest page the API serves; the section shows the first users by name. */
const PAGE_SIZE = 100;

/**
 * The users card of the repository settings (RPS-2877): every user with their permission on the repository and
 * where it comes from, their role (direct) or a team. Closed until opened, like the audit log card.
 */
@Component({
  selector: 'app-repo-users',
  imports: [RouterLink],
  templateUrl: './repo-users.component.html',
})
export class RepoUsersComponent {
  @Input({ required: true }) repoName!: string;

  isOpen = false;
  users: RepoUserListItem[] = [];

  constructor(private readonly repoUsersApi: RepoUsersApi) {}

  onToggle(): void {
    this.isOpen = !this.isOpen;
    if (this.isOpen) {
      this.loadUsers();
    }
  }

  loadUsers(): void {
    firstValueFrom(this.repoUsersApi.listRepoUsers(this.repoName, undefined, 0, PAGE_SIZE))
      .then((page) => (this.users = page.content ?? []))
      .catch(() => undefined);
  }

  /** The level of the permission, in words. */
  levelOf(user: RepoUserListItem): string {
    if (user.canManage) {
      return 'Manage';
    }
    return user.canWrite ? 'Write' : 'Read';
  }
}
