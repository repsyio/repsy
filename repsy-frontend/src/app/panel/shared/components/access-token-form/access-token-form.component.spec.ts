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
import { FormBuilder } from '@angular/forms';
import { of, throwError } from 'rxjs';

import { AccessTokenCreated, AccessTokensApi, AccessTokenScope, ProfileInfo } from '../../../../../generated/api';
import { ProfileService } from '../../../pages/profile/services/profile.service';
import { ToastService } from '../toast/toast.service';
import { AccessTokenFormComponent, SSO_MANAGED_TOKEN_MAX_DAYS } from './access-token-form.component';

describe('AccessTokenFormComponent', () => {
  let api: jasmine.SpyObj<AccessTokensApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let profile: jasmine.SpyObj<ProfileService>;
  let component: AccessTokenFormComponent;
  const createdToken = {
    id: 'i',
    name: 'n',
    scopes: ['repo:read'],
    token: 'rut-secret',
  } as unknown as AccessTokenCreated;

  beforeEach(() => {
    api = jasmine.createSpyObj<AccessTokensApi>('AccessTokensApi', ['createAccessToken']);
    api.createAccessToken.and.returnValue(of(createdToken) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    profile = jasmine.createSpyObj<ProfileService>('ProfileService', ['get']);
    profile.get.and.returnValue(of({ role: 'USER' } as ProfileInfo));
    component = new AccessTokenFormComponent(api, new FormBuilder(), toast, profile);
  });

  function init(name: string, scopes: AccessTokenScope[]): void {
    component.initialName = name;
    component.initialScopes = scopes;
    component.ngOnInit();
  }

  it('starts with the pre-filled name and scopes and the longest expiry', () => {
    init('Repsy CLI', ['repo:read', 'repo:write']);

    expect(component.form.value.name).toBe('Repsy CLI');
    expect([...component.selectedScopes]).toEqual(['repo:read', 'repo:write']);
    expect(component.form.value.expirationDate).toBe(component.maxDate);
    expect(component.canSubmit).toBeTrue();
  });

  it('cuts a name longer than 80 characters', () => {
    init('x'.repeat(200), ['repo:read']);

    expect(component.form.value.name).toHaveSize(80);
  });

  it('does not submit without a scope, nor without a name', () => {
    init('cli', []);
    component.submit();
    expect(component.canSubmit).toBeFalse();
    expect(api.createAccessToken).not.toHaveBeenCalled();

    component.selectScope('repo:read');
    component.form.patchValue({ name: '  ' });
    expect(component.form.value.name.trim()).toBe('');
  });

  it('is blocked, with the reason, while the limit is reached', () => {
    init('cli', ['repo:read']);
    component.blockedReason = 'limit';

    expect(component.canSubmit).toBeFalse();
    component.submit();
    expect(api.createAccessToken).not.toHaveBeenCalled();
  });

  it('has no way to ask for a token without an expiry', () => {
    init('cli', ['repo:read']);
    component.form.patchValue({ expirationDate: null });

    expect(component.canSubmit).toBeFalse();
  });

  it('allows the last day of the window and refuses the day after', () => {
    init('cli', ['repo:read']);
    component.form.patchValue({ expirationDate: component.maxDate });
    expect(component.canSubmit).toBeTrue();

    const dayAfter = new Date(Date.parse(component.maxDate + 'T00:00:00Z') + 86_400_000).toISOString().slice(0, 10);
    component.form.patchValue({ expirationDate: dayAfter });
    expect(component.canSubmit).toBeFalse();
  });

  it('refuses a date outside tomorrow..one year', () => {
    init('cli', ['repo:read']);
    component.form.patchValue({ expirationDate: '2000-01-01' });

    expect(component.expirationInvalid).toBeTrue();
    expect(component.canSubmit).toBeFalse();
  });

  it('creates the token with the selected scopes only, in the offered order, and emits it once', () => {
    init('cli', []);
    component.selectScope('repo:write');
    component.selectScope('repo:read');
    component.selectScope('repo:manage');
    component.deselectScope('repo:manage');
    const emitted: AccessTokenCreated[] = [];
    component.created.subscribe((t) => emitted.push(t));

    component.submit();

    const payload = api.createAccessToken.calls.mostRecent().args[0];
    expect(payload.name).toBe('cli');
    // An array on purpose: HttpClient would serialise a Set as {}.
    expect(Array.isArray(payload.scopes)).toBeTrue();
    expect(payload.scopes as unknown).toEqual(['repo:read', 'repo:write']);
    expect(payload.expirationDate).toBeDefined();
    expect(emitted).toEqual([createdToken]);
    expect(toast.show).toHaveBeenCalledOnceWith('Access token created successfully.', 'success');
    expect(component.loading).toBeFalse();
  });

  describe('the scopes on offer by role', () => {
    const offered = (): string[] => component.scopeOptions.map((s) => s.scope);

    it('offers repo:manage to an administrator', () => {
      profile.get.and.returnValue(of({ role: 'ADMIN' } as ProfileInfo));
      init('cli', ['repo:read']);

      expect(offered()).toEqual(['repo:read', 'repo:write', 'repo:manage']);
    });

    it('does not offer repo:manage to a user who is not an administrator', () => {
      init('cli', ['repo:read']);

      expect(offered()).toEqual(['repo:read', 'repo:write']);
    });

    it('does not offer repo:manage while the profile is unknown or when it fails', () => {
      profile.get.and.returnValue(throwError(() => new Error('boom')));
      init('cli', ['repo:read']);

      expect(offered()).toEqual(['repo:read', 'repo:write']);
    });

    it('drops a repo:manage that a link asked for when the user is not an administrator', () => {
      init('cli', ['repo:read', 'repo:manage']);

      expect([...component.selectedScopes]).toEqual(['repo:read']);
    });

    it('keeps a repo:manage that a link asked for when the user is an administrator', () => {
      profile.get.and.returnValue(of({ role: 'ADMIN' } as ProfileInfo));
      init('cli', ['repo:read', 'repo:manage']);

      expect([...component.selectedScopes].sort()).toEqual(['repo:manage', 'repo:read']);
    });

    it('does not offer scan:read: repo:read covers the scan results (RPS-2436)', () => {
      init('ci', ['repo:read']);

      expect(offered()).not.toContain('scan:read');
    });

    it('never sends repo:manage for a user who is not an administrator', () => {
      init('cli', ['repo:read']);
      component.selectScope('repo:manage');

      component.submit();

      expect(api.createAccessToken.calls.mostRecent().args[0].scopes as unknown).toEqual(['repo:read']);
    });
  });
  it('says the name is in use when the server answers accessTokenNameInUse, until the name changes', () => {
    init('ci', ['repo:read']);
    api.createAccessToken.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 409, error: { status: 409, code: 'accessTokenNameInUse' } }),
      ) as never,
    );

    component.submit();

    expect(component.isNameInUse).toBeTrue();
    expect(component.form.enabled).toBeTrue();
    component.form.get('name')?.setValue('ci-2');
    expect(component.isNameInUse).toBeFalse();
  });

  describe('the 90-day cap of a user single sign-on manages (RPS-2933)', () => {
    const tooLate = (): HttpErrorResponse =>
      new HttpErrorResponse({ status: 400, error: { status: 400, code: 'accessTokenExpirationTooLate' } });
    const daysAhead = (days: number): string => new Date(Date.now() + days * 86_400_000).toISOString().slice(0, 10);

    it('lowers the latest date to 90 days and moves a later pick there', () => {
      api.createAccessToken.and.returnValue(throwError(tooLate) as never);
      init('cli', ['repo:read']);

      component.submit();

      expect(component.isSsoCapped).toBeTrue();
      expect(component.maxDate).toBe(daysAhead(SSO_MANAGED_TOKEN_MAX_DAYS));
      expect(component.form.value.expirationDate).toBe(component.maxDate);
      expect(component.canSubmit).toBeTrue();
    });

    it('keeps an earlier pick', () => {
      api.createAccessToken.and.returnValue(throwError(tooLate) as never);
      init('cli', ['repo:read']);
      component.form.patchValue({ expirationDate: daysAhead(30) });

      component.submit();

      expect(component.form.value.expirationDate).toBe(daysAhead(30));
    });

    it('is not learned from another failure', () => {
      api.createAccessToken.and.returnValue(
        throwError(
          () => new HttpErrorResponse({ status: 500, error: { status: 500, code: 'internalError' } }),
        ) as never,
      );
      init('cli', ['repo:read']);

      component.submit();

      expect(component.isSsoCapped).toBeFalse();
      expect(component.maxDate).toBe(daysAhead(365));
    });
  });

  it('does not blame the name for another failure', () => {
    init('ci', ['repo:read']);
    api.createAccessToken.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 400, error: { status: 400, code: 'validationError' } }),
      ) as never,
    );

    component.submit();

    expect(component.isNameInUse).toBeFalse();
  });
});
