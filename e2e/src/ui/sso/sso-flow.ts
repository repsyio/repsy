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

/**
 * RPS-2936: the steps the SSO specs share (ported from Repsy Cloud's RPS-2865 `sso-flow.ts`). The panel API calls go
 * straight to the stack; the sign-in goes through the page, Keycloak's own form included.
 */
import { expect, type Page, type Request } from '@playwright/test';

import { env } from '../../env.js';
import { target } from '../../target.js';
import type { UiSession } from '../session.js';
import { KEYCLOAK_HOSTNAME, keycloakUrl, type KeycloakUser } from './keycloak.js';

/** A call of the panel API with `authorization` (a session, or a header value); the body is JSON when given. */
export async function api(
  authorization: UiSession | string,
  method: string,
  path: string,
  body?: unknown,
): Promise<Response> {
  return fetch(`${env.apiBaseUrl}${path}`, {
    method,
    headers: {
      Authorization:
        typeof authorization === 'string' ? authorization : `Bearer ${authorization.token}`,
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

/** As `api`, failing the test on anything but a 2xx; the JSON answer, if any. */
export async function apiOk<T = unknown>(
  authorization: UiSession | string,
  method: string,
  path: string,
  body?: unknown,
): Promise<T> {
  const response = await api(authorization, method, path, body);
  const text = await response.text();
  expect(response.status, `${method} ${path}: ${text}`).toBeLessThan(300);
  return (text ? JSON.parse(text) : undefined) as T;
}

/** The `code` of a problem+json answer. */
export async function codeOf(response: Response): Promise<string | undefined> {
  const text = await response.text();
  try {
    return (JSON.parse(text) as { code?: string }).code;
  } catch {
    return undefined;
  }
}

/** The rows of a list answer, paged or not. */
export function rowsOf<T>(body: unknown): T[] {
  return (Array.isArray(body) ? body : ((body as { content?: T[] }).content ?? [])) as T[];
}

/** HTTP Basic credentials. */
export function basic(username: string, secret: string): string {
  return `Basic ${Buffer.from(`${username}:${secret}`).toString('base64')}`;
}

/** Lets the page reach Keycloak: the UI defaults abort every origin that is not the stack's. */
export async function allowKeycloak(page: Page): Promise<void> {
  const origin = new URL(keycloakUrl()).origin;
  await page.route(
    (url) => url.origin === origin,
    (route) => route.continue(),
  );
}

/** Fills Keycloak's sign-in form as `user`; the page must be on it or on its way there. */
export async function signInAtKeycloak(page: Page, user: KeycloakUser): Promise<void> {
  await page.waitForURL((url) => url.hostname === KEYCLOAK_HOSTNAME);
  await page.locator('#username').fill(user.username);
  await page.locator('#password').fill(user.password);
  await page.locator('#kc-login').click();
}

/**
 * Starts "Sign in with SSO" on the login page (`/login`, or `loginPath` when a guard sent the page there) and signs
 * `user` in at Keycloak. Does not wait for the outcome: `signInWithSso` does, and a refusal ends on `/sso/callback`.
 */
export async function startSsoSignIn(
  page: Page,
  user: KeycloakUser,
  loginPath = '/login',
): Promise<void> {
  await allowKeycloak(page);
  if (loginPath) {
    await page.goto(loginPath);
  }
  await page.getByTestId('login-sso').click();
  await signInAtKeycloak(page, user);
}

/**
 * Signs `user` in with "Sign in with SSO" on the login page: Keycloak's form takes the password, and the panel ends
 * signed in. The page must have no session yet. Returns the session the panel keeps.
 */
export async function signInWithSso(page: Page, user: KeycloakUser): Promise<UiSession> {
  await startSsoSignIn(page, user);
  await waitForPanel(
    page,
    (url) => !url.pathname.startsWith('/sso/') && !url.pathname.startsWith('/login'),
  );
  return readSession(page);
}

/**
 * Waits until the page is back on the panel's origin and `isDone` holds. On failure it names every document the browser
 * asked for since the call, so a redirect to a host or port nobody listens on shows its URL (Cloud's RPS-2926).
 */
export async function waitForPanel(
  page: Page,
  isDone: (url: URL) => boolean = () => true,
): Promise<void> {
  const panel = new URL(target.ui.frontendBaseUrl()).origin;
  const visited: string[] = [];
  const onRequest = (request: Request): void => {
    if (request.isNavigationRequest() && request.frame() === page.mainFrame()) {
      visited.push(`${request.method()} ${request.url()}`);
    }
  };
  page.on('request', onRequest);
  try {
    await page.waitForURL((url) => url.origin === panel && isDone(url));
  } catch (error) {
    throw new Error(
      `expected the browser back on the panel (${panel}); it went to:\n  ${visited.join('\n  ') || page.url()}\n${String(error)}`,
    );
  } finally {
    page.off('request', onRequest);
  }
}

/** The session the panel keeps in its storage. */
export async function readSession(page: Page): Promise<UiSession> {
  const keys = target.ui.sessionStorageKeys;
  await expect
    .poll(() => page.evaluate((k) => window.localStorage.getItem(k), keys.token))
    .toBeTruthy();
  return page.evaluate(
    (k) => ({
      username: window.localStorage.getItem(k.username) ?? '',
      token: window.localStorage.getItem(k.token) ?? '',
      refreshToken: window.localStorage.getItem(k.refreshToken) ?? '',
    }),
    keys,
  );
}
