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

/**
 * SSO-02 (RPS-2935): "Sign in with SSO" on the login page against stubs of the sign-in routes of RPS-2931, so the
 * stack needs no identity provider: the status shows the button, the start answers the browser with the callback
 * redirect the IdP round trip ends in, the hand-off code is exchanged for the harness admin's session and the
 * browser lands on the page it asked for. The refusals and the link of an existing user are explained on
 * `/sso/callback`. Signing in through a real identity provider is SSO-OS 8/9 (RPS-2936).
 */
import { ERROR_CODES } from '../../../src/error-codes.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import {
  type LoginInfo,
  SsoProtocol,
  type SsoSessionForm,
  type SsoStatusInfo,
} from '../../../src/ui/stub-models.js';
import { fulfillJson } from '../../../src/ui/stub-responses.js';

const STATUS_URL = /\/api\/auth\/sso$/;
const START_URL = /\/api\/auth\/sso\/start(\?|$)/;
const SESSIONS_URL = /\/api\/auth\/sso\/sessions$/;
const HANDOFF_CODE = 'rsc-e2e';

// @cloud-skip: Repsy Cloud signs in through an organization's connection, found by the work e-mail.
test.describe('SSO-02 sign in with SSO', { tag: ['@cloud-skip'] }, () => {
  test('the login page hides the button while no connection is on', async ({ page }) => {
    await page.route(STATUS_URL, (route) =>
      fulfillJson<SsoStatusInfo>(route, 200, { enabled: false }),
    );

    await page.goto('/login');

    await expect(page.getByTestId('login-submit')).toBeVisible();
    await expect(page.getByTestId('login-sso')).toHaveCount(0);
  });

  test('a person signs in through SSO and lands on the page asked for', async ({
    page,
    adminSession,
  }) => {
    const exchanged: SsoSessionForm[] = [];
    let startUrl = '';
    await page.route(STATUS_URL, (route) =>
      fulfillJson<SsoStatusInfo>(route, 200, { enabled: true, protocol: SsoProtocol.OIDC }),
    );
    // The IdP round trip, short-cut: the start answers with the redirect the API's callback ends in.
    await page.route(START_URL, async (route) => {
      startUrl = route.request().url();
      const returnUrl = new URL(startUrl).searchParams.get('returnUrl') ?? '/';
      await route.fulfill({
        status: 302,
        headers: {
          Location: `/sso/callback?code=${HANDOFF_CODE}&returnUrl=${encodeURIComponent(returnUrl)}`,
        },
      });
    });
    await page.route(SESSIONS_URL, async (route) => {
      exchanged.push(route.request().postDataJSON() as SsoSessionForm);
      await fulfillJson<LoginInfo>(route, 200, {
        username: adminSession.username,
        token: adminSession.token,
        refreshToken: adminSession.refreshToken,
      } as LoginInfo);
    });

    // AuthGuard sends the anonymous visitor of /repositories to the login form, remembering the page.
    await page.goto('/repositories');
    await page.getByTestId('login-sso').click();

    await expect(page).toHaveURL(/\/repositories$/);
    expect(new URL(startUrl).searchParams.get('returnUrl')).toBe('/repositories');
    expect(exchanged).toEqual([{ code: HANDOFF_CODE }]);
  });

  test('a refused sign-in is explained on the callback page', async ({ page }) => {
    await page.goto(`/sso/callback?error=${ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED}`);

    await expect(page.getByTestId('sso-callback-error-title')).toHaveText(
      'Your e-mail domain is not allowed',
    );
    await page.getByTestId('sso-callback-back').click();
    await expect(page.getByTestId('login-submit')).toBeVisible();
  });

  test('an existing user is asked to sign in with its password before the link', async ({
    page,
  }) => {
    await page.goto(`/sso/callback?error=${ERROR_CODES.SSO_LINK_REQUIRED}&link=rsl-e2e`);

    await expect(page.getByTestId('sso-callback-link')).toBeVisible();
    await page.getByTestId('sso-callback-link-continue').click();

    await expect(page).toHaveURL(/\/login\?returnUrl=%2Fsso%2Flink$/);
    expect(await page.evaluate(() => sessionStorage.getItem('repsy-sso-link'))).toBe('rsl-e2e');
  });
});
