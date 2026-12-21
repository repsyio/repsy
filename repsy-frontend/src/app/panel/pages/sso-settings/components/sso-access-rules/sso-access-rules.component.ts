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

import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';

import { SsoAccessRuleInfo, SsoApi, TeamItem, TeamsApi } from '../../../../../../generated/api';
import { problemCode, problemDetail } from '../../../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../../../shared/interceptors/error-handler.interceptor';
import { idFactory } from '../../../../../shared/utils/unique-id';
import { DangerModalService } from '../../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import {
  accessRuleErrorOf,
  accessRuleFormOf,
  ADMIN_TARGET,
  MAX_ACCESS_RULES,
  targetOf,
  teamTargetOf,
} from '../../utils/sso-access-rule.utils';

const silent = (): { context: HttpContext } => ({ context: new HttpContext().set(SILENT_ERROR, true) });

/** The teams the target select offers: the first page of the largest size the API allows. */
const TEAM_PAGE_SIZE = 100;

/**
 * The access rules of the SSO connection (RPS-2934): each maps an IdP group, or every SSO user, to a team or to the
 * ADMIN role, applied at the user's next SSO sign-in. Shown only while a connection exists.
 */
@Component({
  selector: 'app-sso-access-rules',
  imports: [FormsModule],
  templateUrl: './sso-access-rules.component.html',
})
export class SsoAccessRulesComponent implements OnInit {
  readonly id = idFactory('sso-access-rules');
  readonly adminTarget = ADMIN_TARGET;
  readonly maxRules = MAX_ACCESS_RULES;

  rules: SsoAccessRuleInfo[] = [];
  teams: TeamItem[] = [];
  isLoading = true;
  hasLoadFailed = false;
  isSaving = false;
  /** The rule being changed, or null while the form adds a new one. */
  editingId: string | null = null;
  group = '';
  target = ADMIN_TARGET;
  error: string | null = null;

  constructor(
    private readonly ssoApi: SsoApi,
    private readonly teamsApi: TeamsApi,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
  ) {}

  get isFull(): boolean {
    return this.editingId === null && this.rules.length >= MAX_ACCESS_RULES;
  }

  ngOnInit(): void {
    this.load();
    firstValueFrom(this.teamsApi.listTeams(0, TEAM_PAGE_SIZE, undefined, 'body', false, silent()))
      .then((page) => (this.teams = page.content ?? []))
      .catch(() => (this.teams = []));
  }

  load(): void {
    this.isLoading = true;
    firstValueFrom(this.ssoApi.listSsoAccessRules('body', false, silent()))
      .then((rules) => {
        this.rules = rules;
        this.hasLoadFailed = false;
      })
      .catch(() => (this.hasLoadFailed = true))
      .finally(() => (this.isLoading = false));
  }

  teamTarget(slug: string): string {
    return teamTargetOf(slug);
  }

  /** What a rule gives: the ADMIN role, or the team by its name (its slug when the team is not listed). */
  targetLabel(rule: SsoAccessRuleInfo): string {
    if (!rule.team) {
      return 'ADMIN role';
    }
    const team = this.teams.find((t) => t.slug === rule.team);
    return `Team ${team?.name ?? rule.team}`;
  }

  /** Whether the stored rule names a team the select does not list, so editing keeps it selectable. */
  get isUnlistedTeam(): boolean {
    return this.target !== ADMIN_TARGET && !this.teams.some((t) => teamTargetOf(t.slug) === this.target);
  }

  edit(rule: SsoAccessRuleInfo): void {
    this.editingId = rule.id;
    this.group = rule.group ?? '';
    this.target = targetOf(rule);
    this.error = null;
  }

  cancel(): void {
    this.editingId = null;
    this.group = '';
    this.target = ADMIN_TARGET;
    this.error = null;
  }

  save(): void {
    if (this.isSaving || this.isFull) {
      return;
    }
    const form = accessRuleFormOf(this.group, this.target);
    const call = this.editingId
      ? this.ssoApi.updateSsoAccessRule(this.editingId, form, 'body', false, silent())
      : this.ssoApi.createSsoAccessRule(form, 'body', false, silent());
    const isChange = this.editingId !== null;
    this.isSaving = true;
    this.error = null;
    firstValueFrom(call)
      .then(() => {
        this.toastService.show(isChange ? 'Access rule saved' : 'Access rule added', 'success');
        this.cancel();
        this.load();
      })
      .catch((res: HttpErrorResponse) => {
        this.error = accessRuleErrorOf(problemCode(res)) ?? problemDetail(res) ?? 'The access rule could not be saved';
      })
      .finally(() => (this.isSaving = false));
  }

  remove(rule: SsoAccessRuleInfo): void {
    this.dangerModalService.showWithMessage(
      'Delete this access rule?',
      'Delete',
      `${rule.group ? `Members of ${rule.group}` : 'SSO users'} no longer get the ${this.targetLabel(rule)} from it ` +
        'at their next sign-in.',
      () => {
        firstValueFrom(this.ssoApi.deleteSsoAccessRule(rule.id))
          .then(() => {
            this.toastService.show('Access rule deleted', 'success');
            if (this.editingId === rule.id) {
              this.cancel();
            }
            this.load();
          })
          .catch(() => undefined);
      },
    );
  }
}
