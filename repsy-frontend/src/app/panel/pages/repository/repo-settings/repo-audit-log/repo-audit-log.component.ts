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

import { Component, Input } from '@angular/core';

import { AuditLogComponent } from '../../../../shared/components/audit-log/audit-log.component';

/**
 * The audit log card of the repository settings (RPS-2849): closed until opened, so the settings page does not load
 * the events on every visit. The list is by the repository's id, so it includes the events of its earlier names.
 */
@Component({
  selector: 'app-repo-audit-log',
  standalone: true,
  imports: [AuditLogComponent],
  templateUrl: './repo-audit-log.component.html',
})
export class RepoAuditLogComponent {
  @Input({ required: true }) repoName!: string;

  isOpen = false;

  onToggle(): void {
    this.isOpen = !this.isOpen;
  }
}
