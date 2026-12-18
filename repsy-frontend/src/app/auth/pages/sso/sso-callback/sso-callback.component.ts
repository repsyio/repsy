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

import { Component, OnInit } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { RETURN_URL_PARAM } from '../../../utils/return-url';
import { AuthService } from '../../services/auth.service';
import { SsoAuthService, SsoCallError } from '../services/sso-auth.service';
import { SsoMessage, ssoMessageOf } from '../utils/sso-messages';

/** Where the person links the SSO identity once signed in with the password of the existing user. */
export const SSO_LINK_URL = '/sso/link';

/**
 * `/sso/callback` (RPS-2935): where the API sends the browser back after an SSO sign-in. A `code` is exchanged for a
 * session and the person goes on to the page the sign-in started for (so `/cli/auth` and `/connector/auth`
 * continue); an `error` is explained. `ssoLinkRequired` keeps the `link` token and asks the person to sign in with
 * the password of the existing user first: a user is never taken over by its name alone.
 */
@Component({
  selector: 'app-sso-callback',
  imports: [RouterLink],
  templateUrl: './sso-callback.component.html',
})
export class SsoCallbackComponent implements OnInit {
  message: SsoMessage | null = null;
  needsLink = false;
  isSignedIn = false;
  isWorking = true;

  constructor(
    private readonly route: ActivatedRoute,
    private readonly router: Router,
    private readonly ssoAuth: SsoAuthService,
    private readonly authService: AuthService,
  ) {}

  ngOnInit(): void {
    const params = this.route.snapshot.queryParamMap;
    const code = params.get('code');
    const error = params.get('error');
    const link = params.get('link');

    if (code) {
      this.ssoAuth
        .createSession(code)
        .then(() => this.router.navigateByUrl(this.ssoAuth.takeReturnUrl(params.get(RETURN_URL_PARAM))))
        .catch((err: unknown) => this.fail(err instanceof SsoCallError ? err.code : null));
      return;
    }

    if (error === ERROR_CODES.SSO_LINK_REQUIRED && link) {
      this.ssoAuth.storeLinkToken(link);
      this.needsLink = true;
      this.isSignedIn = this.authService.isAuthenticated();
      this.isWorking = false;
      return;
    }

    this.fail(error);
  }

  /** Links at once for a person already signed in, else sends them to the login form, which returns to the link. */
  continueToLink(): void {
    if (this.isSignedIn) {
      void this.router.navigateByUrl(SSO_LINK_URL);
      return;
    }
    void this.router.navigate(['/login'], { queryParams: { [RETURN_URL_PARAM]: SSO_LINK_URL } });
  }

  private fail(code: string | null): void {
    this.message = ssoMessageOf(code);
    this.isWorking = false;
  }
}
