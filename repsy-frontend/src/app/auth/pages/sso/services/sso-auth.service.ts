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
import { Injectable } from '@angular/core';
import { firstValueFrom, Observable } from 'rxjs';

import { environment } from '../../../../../environments/environment';
import { AuthApi, SsoStatusInfo } from '../../../../../generated/api';
import { problemCode } from '../../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../../shared/interceptors/error-handler.interceptor';
import { RETURN_URL_PARAM, safeReturnUrl } from '../../../utils/return-url';
import { AuthService } from '../../services/auth.service';

/** The path of the API that starts an SSO sign-in (RPS-2931). */
export const SSO_START_PATH = '/api/auth/sso/start';

/** Where the `link` token of an `ssoLinkRequired` callback waits while the person signs in with a password. */
const LINK_TOKEN_KEY = 'repsy-sso-link';

/**
 * Where the page the sign-in started for waits. The API carries it through the identity provider and back on a
 * successful callback, but not on `ssoLinkRequired`, so the link goes on to it from here.
 */
const RETURN_URL_KEY = 'repsy-sso-return-url';

const silent = (): HttpContext => new HttpContext().set(SILENT_ERROR, true);

/** What a failed call answers: the stable `code` of the problem, or `null` when it carried none. */
export class SsoCallError extends Error {
  constructor(readonly code: string | null) {
    super(code ?? 'unknown');
  }
}

/** The API route that starts the sign-in, carrying `returnUrl` only when it is a safe path of the panel. */
export function ssoStartUrlOf(apiBaseUrl: string, returnUrl?: string | null): string {
  const url = `${apiBaseUrl}${SSO_START_PATH}`;
  const safe = safeReturnUrl(returnUrl);
  return safe ? `${url}?${RETURN_URL_PARAM}=${encodeURIComponent(safe)}` : url;
}

/**
 * The sign-in through the instance's SSO connection (RPS-2935, on the routes of RPS-2931): whether the login page
 * offers it, the browser redirect to `/api/auth/sso/start`, the exchange of the hand-off code for a session, and the
 * link of an SSO identity to an existing user after a password sign-in.
 */
@Injectable({ providedIn: 'root' })
export class SsoAuthService {
  constructor(
    private readonly authApi: AuthApi,
    private readonly authService: AuthService,
  ) {}

  /** Whether a connection is on; `{enabled: false}` when the status cannot be read, so the login form still works. */
  fetchStatus(): Promise<SsoStatusInfo> {
    return firstValueFrom(this.authApi.getSsoStatus('body', false, { context: silent() })).catch(() => ({
      enabled: false,
    }));
  }

  /** Leaves the panel for the identity provider, remembering `returnUrl` for the way back. */
  start(returnUrl?: string | null): void {
    const safe = safeReturnUrl(returnUrl);
    if (safe) {
      sessionStorage.setItem(RETURN_URL_KEY, safe);
    } else {
      sessionStorage.removeItem(RETURN_URL_KEY);
    }
    this.goTo(ssoStartUrlOf(environment.apiBaseUrl, safe));
  }

  /** A full page load, because the identity provider is another site. */
  goTo(url: string): void {
    window.location.assign(url);
  }

  /** Exchanges the one-time hand-off code for a session and stores it, like a password sign-in. */
  async createSession(code: string): Promise<void> {
    const info = await this.call(this.authApi.createSsoSession({ code }, 'body', false, { context: silent() }));
    this.authService.updateLoginInfo(info);
  }

  /** Links the SSO identity of the stored `link` token to the signed-in user, then forgets the token. */
  async link(token: string): Promise<void> {
    await this.call(this.authApi.linkSsoIdentity({ token }, 'body', false, { context: silent() }));
    this.clearLinkToken();
  }

  storeLinkToken(token: string): void {
    sessionStorage.setItem(LINK_TOKEN_KEY, token);
  }

  findLinkToken(): string | null {
    return sessionStorage.getItem(LINK_TOKEN_KEY);
  }

  clearLinkToken(): void {
    sessionStorage.removeItem(LINK_TOKEN_KEY);
  }

  /** The page the sign-in started for, once: `preferred` (the callback's own `returnUrl`) wins, else the stored one. */
  takeReturnUrl(preferred?: string | null): string {
    const stored = sessionStorage.getItem(RETURN_URL_KEY);
    sessionStorage.removeItem(RETURN_URL_KEY);
    return safeReturnUrl(preferred) ?? safeReturnUrl(stored) ?? '/';
  }

  private call<T>(request: Observable<T>): Promise<T> {
    return firstValueFrom(request).catch((res: HttpErrorResponse) => {
      throw new SsoCallError(problemCode(res) ?? null);
    });
  }
}
