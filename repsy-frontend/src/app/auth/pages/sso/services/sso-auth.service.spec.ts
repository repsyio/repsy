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
import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { AuthApi, LoginInfo } from '../../../../../generated/api';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { AuthService } from '../../services/auth.service';
import { SsoAuthService, SsoCallError, ssoStartUrlOf } from './sso-auth.service';

describe('SsoAuthService', () => {
  let authApi: jasmine.SpyObj<AuthApi>;
  let authService: jasmine.SpyObj<AuthService>;
  let service: SsoAuthService;

  beforeEach(() => {
    sessionStorage.clear();
    authApi = jasmine.createSpyObj<AuthApi>('AuthApi', ['getSsoStatus', 'createSsoSession', 'linkSsoIdentity']);
    authService = jasmine.createSpyObj<AuthService>('AuthService', ['updateLoginInfo']);
    TestBed.configureTestingModule({
      providers: [
        { provide: AuthApi, useValue: authApi },
        { provide: AuthService, useValue: authService },
      ],
    });
    service = TestBed.inject(SsoAuthService);
  });

  afterEach(() => sessionStorage.clear());

  it('builds the start URL with a safe return URL only', () => {
    expect(ssoStartUrlOf('https://repsy.local', '/cli/auth?port=4242')).toBe(
      'https://repsy.local/api/auth/sso/start?returnUrl=%2Fcli%2Fauth%3Fport%3D4242',
    );
    expect(ssoStartUrlOf('https://repsy.local', '//evil.example')).toBe('https://repsy.local/api/auth/sso/start');
    expect(ssoStartUrlOf('', null)).toBe('/api/auth/sso/start');
  });

  it('reads the status, and offers no SSO when it cannot', async () => {
    authApi.getSsoStatus.and.returnValue(of({ enabled: true, protocol: 'OIDC' }) as never);
    expect(await service.fetchStatus()).toEqual({ enabled: true, protocol: 'OIDC' });

    authApi.getSsoStatus.and.returnValue(throwError(() => new HttpErrorResponse({ status: 0 })));
    expect(await service.fetchStatus()).toEqual({ enabled: false });
  });

  it('leaves for the identity provider and remembers the return URL for the way back', () => {
    const goTo = spyOn(service, 'goTo');

    service.start('/connector/auth?request=rmq-1');

    expect(goTo).toHaveBeenCalledOnceWith(jasmine.stringContaining('/api/auth/sso/start?returnUrl='));
    expect(service.takeReturnUrl()).toBe('/connector/auth?request=rmq-1');
    expect(service.takeReturnUrl()).toBe('/');
  });

  it('forgets an earlier return URL when a sign-in starts without one', () => {
    spyOn(service, 'goTo');
    service.start('/repositories');

    service.start(null);

    expect(service.takeReturnUrl()).toBe('/');
  });

  it("prefers the callback's own return URL to the stored one, and never an unsafe one", () => {
    spyOn(service, 'goTo');
    service.start('/stored');

    expect(service.takeReturnUrl('https://evil.example')).toBe('/stored');

    service.start('/stored');
    expect(service.takeReturnUrl('/from-callback')).toBe('/from-callback');
  });

  it('stores the session the hand-off code is exchanged for', async () => {
    const info: LoginInfo = { username: 'alice', token: 't', refreshToken: 'r' } as LoginInfo;
    authApi.createSsoSession.and.returnValue(of(info) as never);

    await service.createSession('rsc-1');

    expect(authApi.createSsoSession.calls.mostRecent().args[0]).toEqual({ code: 'rsc-1' });
    expect(authService.updateLoginInfo).toHaveBeenCalledOnceWith(info);
  });

  it('answers the code of a refused call', async () => {
    authApi.createSsoSession.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 400, error: { code: ERROR_CODES.SSO_HANDOFF_INVALID } })),
    );

    await expectAsync(service.createSession('rsc-1')).toBeRejectedWith(
      new SsoCallError(ERROR_CODES.SSO_HANDOFF_INVALID),
    );
    expect(authService.updateLoginInfo).not.toHaveBeenCalled();
  });

  it('links with the stored token and forgets it', async () => {
    authApi.linkSsoIdentity.and.returnValue(of(null) as never);
    service.storeLinkToken('rsl-1');

    await service.link(service.findLinkToken()!);

    expect(authApi.linkSsoIdentity.calls.mostRecent().args[0]).toEqual({ token: 'rsl-1' });
    expect(service.findLinkToken()).toBeNull();
  });
});
