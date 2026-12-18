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

import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { AuthService } from '../../services/auth.service';
import { SsoAuthService, SsoCallError } from '../services/sso-auth.service';
import { SsoCallbackComponent } from './sso-callback.component';

describe('SsoCallbackComponent', () => {
  let ssoAuth: jasmine.SpyObj<SsoAuthService>;
  let authService: jasmine.SpyObj<AuthService>;
  let router: Router;
  let fixture: ComponentFixture<SsoCallbackComponent>;
  const route = { snapshot: { queryParamMap: convertToParamMap({}) } };

  async function open(params: Record<string, string>): Promise<void> {
    route.snapshot.queryParamMap = convertToParamMap(params);
    fixture = TestBed.createComponent(SsoCallbackComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function text(testId: string): string | undefined {
    return (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testId}"]`)?.textContent?.trim();
  }

  beforeEach(() => {
    ssoAuth = jasmine.createSpyObj<SsoAuthService>('SsoAuthService', [
      'createSession',
      'storeLinkToken',
      'takeReturnUrl',
    ]);
    authService = jasmine.createSpyObj<AuthService>('AuthService', ['isAuthenticated']);
    TestBed.configureTestingModule({
      imports: [SsoCallbackComponent],
      providers: [
        provideRouter([]),
        { provide: SsoAuthService, useValue: ssoAuth },
        { provide: AuthService, useValue: authService },
        { provide: ActivatedRoute, useValue: route },
      ],
    });
    router = TestBed.inject(Router);
    spyOn(router, 'navigateByUrl').and.resolveTo(true);
    spyOn(router, 'navigate').and.resolveTo(true);
  });

  it('exchanges the code and goes on to the page the sign-in started for', async () => {
    ssoAuth.createSession.and.resolveTo();
    ssoAuth.takeReturnUrl.and.returnValue('/cli/auth?port=4242');

    await open({ code: 'rsc-1', returnUrl: '/cli/auth?port=4242' });

    expect(ssoAuth.createSession).toHaveBeenCalledOnceWith('rsc-1');
    expect(ssoAuth.takeReturnUrl).toHaveBeenCalledOnceWith('/cli/auth?port=4242');
    expect(router.navigateByUrl).toHaveBeenCalledOnceWith('/cli/auth?port=4242');
  });

  it('explains a code that no longer works', async () => {
    ssoAuth.createSession.and.rejectWith(new SsoCallError(ERROR_CODES.SSO_HANDOFF_INVALID));

    await open({ code: 'rsc-1' });

    expect(text('sso-callback-error-title')).toBe('The sign-in has expired');
    expect(router.navigateByUrl).not.toHaveBeenCalled();
  });

  it('explains the error the API sent the browser back with', async () => {
    await open({ error: ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED });

    expect(text('sso-callback-error-title')).toBe('Your e-mail domain is not allowed');
    expect(ssoAuth.createSession).not.toHaveBeenCalled();
  });

  it('keeps the link token and sends a signed-out person to the password sign-in first', async () => {
    authService.isAuthenticated.and.returnValue(false);

    await open({ error: ERROR_CODES.SSO_LINK_REQUIRED, link: 'rsl-1' });

    expect(ssoAuth.storeLinkToken).toHaveBeenCalledOnceWith('rsl-1');
    expect(text('sso-callback-link-continue')).toBe('Sign in to link');

    fixture.componentInstance.continueToLink();
    expect(router.navigate).toHaveBeenCalledOnceWith(['/login'], { queryParams: { returnUrl: '/sso/link' } });
  });

  it('links at once for a person already signed in', async () => {
    authService.isAuthenticated.and.returnValue(true);

    await open({ error: ERROR_CODES.SSO_LINK_REQUIRED, link: 'rsl-1' });
    fixture.componentInstance.continueToLink();

    expect(text('sso-callback-link-continue')).toBe('Link my account');
    expect(router.navigateByUrl).toHaveBeenCalledOnceWith('/sso/link');
  });

  it('treats ssoLinkRequired without a token as a failed sign-in', async () => {
    await open({ error: ERROR_CODES.SSO_LINK_REQUIRED });

    expect(ssoAuth.storeLinkToken).not.toHaveBeenCalled();
    expect(text('sso-callback-error-title')).toBe('The sign-in did not work');
  });
});
