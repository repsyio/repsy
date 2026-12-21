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

import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import {
  SsoAccessRuleForm,
  SsoAccessRuleInfo,
  SsoAccessRuleRole,
  SsoApi,
  TeamItem,
  TeamsApi,
} from '../../../../../../generated/api';
import { DangerModalService } from '../../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { MAX_ACCESS_RULES } from '../../utils/sso-access-rule.utils';
import { SsoAccessRulesComponent } from './sso-access-rules.component';

const TEAMS: TeamItem[] = [{ slug: 'backend', name: 'Backend', createdAt: '2026-12-01T00:00:00Z' }];

const rule = (id: string, extra: Partial<SsoAccessRuleInfo>): SsoAccessRuleInfo => ({
  id,
  createdAt: '2026-12-20T10:00:00Z',
  updatedAt: '2026-12-20T10:00:00Z',
  ...extra,
});

const RULES: SsoAccessRuleInfo[] = [
  rule('rule-1', { group: 'engineering', team: 'backend' }),
  rule('rule-2', { group: null, role: SsoAccessRuleRole.Admin }),
];

const problem = (status: number, code: string): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: { status, code, detail: `detail of ${code}` } });

describe('SsoAccessRulesComponent', () => {
  let ssoApi: jasmine.SpyObj<SsoApi>;
  let teamsApi: jasmine.SpyObj<TeamsApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let dangerModal: DangerModalService;
  let fixture: ComponentFixture<SsoAccessRulesComponent>;

  async function create(): Promise<void> {
    fixture = TestBed.createComponent(SsoAccessRulesComponent);
    fixture.detectChanges();
    await settle();
  }

  async function settle(): Promise<void> {
    await fixture.whenStable();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function query<T extends HTMLElement = HTMLElement>(testId: string): T | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  function queryAll(testId: string): HTMLElement[] {
    return Array.from(fixture.nativeElement.querySelectorAll(`[data-testid="${testId}"]`));
  }

  async function fill(group: string, target: string): Promise<void> {
    const input = query<HTMLInputElement>('sso-access-rule-group-input')!;
    input.value = group;
    input.dispatchEvent(new Event('input'));
    const select = query<HTMLSelectElement>('sso-access-rule-target-select')!;
    select.value = target;
    select.dispatchEvent(new Event('change'));
    await settle();
  }

  function sentForm(): SsoAccessRuleForm {
    return ssoApi.createSsoAccessRule.calls.mostRecent().args[0];
  }

  beforeEach(() => {
    ssoApi = jasmine.createSpyObj<SsoApi>('SsoApi', [
      'listSsoAccessRules',
      'createSsoAccessRule',
      'updateSsoAccessRule',
      'deleteSsoAccessRule',
    ]);
    ssoApi.listSsoAccessRules.and.returnValue(of(RULES) as never);
    ssoApi.createSsoAccessRule.and.returnValue(of(RULES[0]) as never);
    ssoApi.updateSsoAccessRule.and.returnValue(of(RULES[0]) as never);
    ssoApi.deleteSsoAccessRule.and.returnValue(of(null) as never);
    teamsApi = jasmine.createSpyObj<TeamsApi>('TeamsApi', ['listTeams']);
    teamsApi.listTeams.and.returnValue(of({ content: TEAMS }) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    TestBed.configureTestingModule({
      imports: [SsoAccessRulesComponent],
      providers: [
        { provide: SsoApi, useValue: ssoApi },
        { provide: TeamsApi, useValue: teamsApi },
        { provide: ToastService, useValue: toast },
      ],
    });
    dangerModal = TestBed.inject(DangerModalService);
  });

  it('lists the rules with their group and what they give', async () => {
    await create();

    expect(queryAll('sso-access-rule-group').map((e) => e.textContent!.trim())).toEqual([
      'engineering',
      'Every SSO user',
    ]);
    expect(queryAll('sso-access-rule-target').map((e) => e.textContent!.trim())).toEqual([
      'Team Backend',
      'ADMIN role',
    ]);
    expect(query('sso-access-rules-count')!.textContent!.trim()).toBe(`2 / ${MAX_ACCESS_RULES}`);
  });

  it('names a team it cannot find by its slug', async () => {
    teamsApi.listTeams.and.returnValue(throwError(() => problem(500, 'internalError')));
    await create();

    expect(queryAll('sso-access-rule-target')[0].textContent!.trim()).toBe('Team backend');
  });

  it('says so when there is no rule', async () => {
    ssoApi.listSsoAccessRules.and.returnValue(of([]) as never);
    await create();

    expect(query('sso-access-rules-empty')).not.toBeNull();
  });

  it('offers to try again when the rules cannot be loaded', async () => {
    ssoApi.listSsoAccessRules.and.returnValue(throwError(() => problem(500, 'internalError')));
    await create();

    expect(query('sso-access-rules-load-failed')).not.toBeNull();

    ssoApi.listSsoAccessRules.and.returnValue(of(RULES) as never);
    query('sso-access-rules-retry')!.click();
    await settle();

    expect(queryAll('sso-access-rule').length).toBe(2);
  });

  it('adds a team rule and reloads the list', async () => {
    await create();
    await fill(' devs ', 'team:backend');

    query<HTMLFormElement>('sso-access-rule-form')!.dispatchEvent(new Event('submit'));
    await settle();

    expect(sentForm()).toEqual({ group: 'devs', team: 'backend', role: null });
    expect(toast.show).toHaveBeenCalledWith('Access rule added', 'success');
    expect(ssoApi.listSsoAccessRules).toHaveBeenCalledTimes(2);
  });

  it('warns that an ADMIN rule makes the members ADMINs', async () => {
    await create();

    expect(query('sso-access-rule-admin-warning')).not.toBeNull();

    await fill('', 'team:backend');

    expect(query('sso-access-rule-admin-warning')).toBeNull();
  });

  it('edits a rule in the form and saves it with its id', async () => {
    await create();

    queryAll('sso-access-rule-edit')[0].click();
    await settle();

    expect(query<HTMLInputElement>('sso-access-rule-group-input')!.value).toBe('engineering');
    expect(query('sso-access-rule-save')!.textContent!.trim()).toBe('Save rule');

    query<HTMLFormElement>('sso-access-rule-form')!.dispatchEvent(new Event('submit'));
    await settle();

    expect(ssoApi.updateSsoAccessRule.calls.mostRecent().args.slice(0, 2)).toEqual([
      'rule-1',
      { group: 'engineering', team: 'backend', role: null },
    ]);
    expect(toast.show).toHaveBeenCalledWith('Access rule saved', 'success');
    expect(query('sso-access-rule-save')!.textContent!.trim()).toBe('Add rule');
  });

  it('cancels an edit back to an empty form', async () => {
    await create();
    queryAll('sso-access-rule-edit')[0].click();
    await settle();

    query('sso-access-rule-cancel')!.click();
    await settle();

    expect(query<HTMLInputElement>('sso-access-rule-group-input')!.value).toBe('');
    expect(query('sso-access-rule-cancel')).toBeNull();
  });

  it('explains a refused rule on the form', async () => {
    ssoApi.createSsoAccessRule.and.returnValue(throwError(() => problem(409, 'ssoAccessRuleExists')));
    await create();

    query<HTMLFormElement>('sso-access-rule-form')!.dispatchEvent(new Event('submit'));
    await settle();

    expect(query('sso-access-rule-error')!.textContent).toContain('already exists');
  });

  it('shows the problem of any other refusal', async () => {
    ssoApi.createSsoAccessRule.and.returnValue(throwError(() => problem(400, 'validationError')));
    await create();

    query<HTMLFormElement>('sso-access-rule-form')!.dispatchEvent(new Event('submit'));
    await settle();

    expect(query('sso-access-rule-error')!.textContent).toContain('detail of validationError');
  });

  it('blocks a new rule past the limit', async () => {
    ssoApi.listSsoAccessRules.and.returnValue(
      of(
        Array.from({ length: MAX_ACCESS_RULES }, (_, i) => rule(`rule-${i}`, { group: `g${i}`, team: 'backend' })),
      ) as never,
    );
    await create();

    expect(query('sso-access-rules-full')).not.toBeNull();
    expect(query<HTMLButtonElement>('sso-access-rule-save')!.disabled).toBeTrue();
  });

  it('deletes a rule only after the danger modal is confirmed', async () => {
    await create();

    queryAll('sso-access-rule-delete')[1].click();

    expect(dangerModal.modal!.message).toContain('SSO users');
    expect(ssoApi.deleteSsoAccessRule).not.toHaveBeenCalled();

    dangerModal.call();
    await settle();

    expect(ssoApi.deleteSsoAccessRule.calls.mostRecent().args[0]).toBe('rule-2');
    expect(toast.show).toHaveBeenCalledWith('Access rule deleted', 'success');
  });

  it('leaves the edit of a rule that is deleted', async () => {
    await create();
    queryAll('sso-access-rule-edit')[0].click();
    await settle();

    queryAll('sso-access-rule-delete')[0].click();
    dangerModal.call();
    await settle();

    expect(query('sso-access-rule-cancel')).toBeNull();
  });
});
