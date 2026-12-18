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
import { provideRouter, Router } from '@angular/router';

import { ToastService } from '../../../../panel/shared/components/toast/toast.service';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { SsoAuthService, SsoCallError } from '../services/sso-auth.service';
import { SsoLinkComponent } from './sso-link.component';

describe('SsoLinkComponent', () => {
  let ssoAuth: jasmine.SpyObj<SsoAuthService>;
  let toast: jasmine.SpyObj<ToastService>;
  let router: Router;
  let fixture: ComponentFixture<SsoLinkComponent>;

  async function open(): Promise<void> {
    fixture = TestBed.createComponent(SsoLinkComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function text(testId: string): string | undefined {
    return (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testId}"]`)?.textContent?.trim();
  }

  beforeEach(() => {
    ssoAuth = jasmine.createSpyObj<SsoAuthService>('SsoAuthService', [
      'findLinkToken',
      'link',
      'clearLinkToken',
      'takeReturnUrl',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    TestBed.configureTestingModule({
      imports: [SsoLinkComponent],
      providers: [
        provideRouter([]),
        { provide: SsoAuthService, useValue: ssoAuth },
        { provide: ToastService, useValue: toast },
      ],
    });
    router = TestBed.inject(Router);
    spyOn(router, 'navigateByUrl').and.resolveTo(true);
  });

  it('links the kept identity and goes on to the page the sign-in started for', async () => {
    ssoAuth.findLinkToken.and.returnValue('rsl-1');
    ssoAuth.link.and.resolveTo();
    ssoAuth.takeReturnUrl.and.returnValue('/connector/auth?request=rmq-1');

    await open();

    expect(ssoAuth.link).toHaveBeenCalledOnceWith('rsl-1');
    expect(toast.show).toHaveBeenCalledOnceWith('Your account is linked to single sign-on', 'success');
    expect(router.navigateByUrl).toHaveBeenCalledOnceWith('/connector/auth?request=rmq-1');
  });

  it('explains a refused link and forgets the token', async () => {
    ssoAuth.findLinkToken.and.returnValue('rsl-1');
    ssoAuth.link.and.rejectWith(new SsoCallError(ERROR_CODES.SSO_LINK_INVALID));

    await open();

    expect(ssoAuth.clearLinkToken).toHaveBeenCalled();
    expect(text('sso-link-error-title')).toBe('The link has expired');
    expect(router.navigateByUrl).not.toHaveBeenCalled();
  });

  it('says the link expired when no token is kept', async () => {
    ssoAuth.findLinkToken.and.returnValue(null);

    await open();

    expect(ssoAuth.link).not.toHaveBeenCalled();
    expect(text('sso-link-error-title')).toBe('The link has expired');
  });
});
