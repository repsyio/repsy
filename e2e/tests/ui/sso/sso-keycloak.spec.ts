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
 * SSO-03 (RPS-2936): single sign-on of the instance end to end against a real identity provider, the Keycloak of the
 * SSO overlay (`./run.sh local up --sso`, README.md "SSO leg"), for the behaviour of RPS-2930..2935. The other SSO
 * specs stub the API; these sign in through Keycloak's own form, over OIDC and SAML.
 *
 * The instance has ONE connection, so the tests run serially and each one writes the connection it needs; the last
 * one removes it. Every Keycloak user is named after a username the seeder reserved (`e2e-<run>-user-<n>`), so the
 * user Repsy makes for it on its first sign-in (JIT, from `preferred_username` or the address) is adopted by the seeder
 * and deleted with the test. Without the overlay the file is skipped; the nightly `sso` leg fails on a skip.
 */
import { optedIn } from '../../../src/stack-overlays.js';
import { RepoType } from '../../../src/api/panel-api.js';
import { ERROR_CODES } from '../../../src/error-codes.js';
import { env } from '../../../src/env.js';
import { repoUrl } from '../../../src/repo-url.js';
import { password as runPassword } from '../../../src/seed/run-id.js';
import type { Seeder } from '../../../src/seed/seeder.js';
import { expect, test } from '../../../src/ui/fixtures.js';
import { CliAuthPage } from '../../../src/ui/pages/access-tokens.js';
import { LoginPage } from '../../../src/ui/pages/login.js';
import { loginSession, type UiSession } from '../../../src/ui/session.js';
import {
  KEYCLOAK_GROUP_DEV,
  KEYCLOAK_GROUP_OPS,
  KEYCLOAK_OIDC_CLIENT_ID,
  KEYCLOAK_OIDC_CLIENT_SECRET,
  KeycloakAdmin,
  keycloakIssuer,
  keycloakSamlMetadataUrl,
  type KeycloakUser,
} from '../../../src/ui/sso/keycloak.js';
import {
  api,
  apiOk,
  basic,
  codeOf,
  readSession,
  rowsOf,
  signInWithSso,
  startSsoSignIn,
  waitForPanel,
} from '../../../src/ui/sso/sso-flow.js';
import { target } from '../../../src/target.js';

const CONNECTION = '/api/sso/connection';
const RULES = `${CONNECTION}/access-rules`;
/** The e-mail domain the connection allows; the outsider of SSO-03-B has another one. */
const ALLOWED_DOMAIN = 'repsy-e2e-sso.test';
const OTHER_DOMAIN = 'not-allowed.test';
/** A protocol refuses a credential with 401 (the clients then ask for another one) or 403. */
const REFUSED = [401, 403];

interface UserItem {
  id: string;
  username: string;
  role: string;
  ssoManaged?: boolean;
  suspendedAt?: string | null;
}

interface AuditItem {
  action: string;
  actorName?: string;
  outcome: string;
  details?: Record<string, unknown>;
}

test.skip(!optedIn('sso'), 'needs the SSO overlay: ./run.sh local up --sso (REPSY_E2E_SSO=1)');

// @cloud-skip: Repsy Cloud's SSO is an organization's, with its own Keycloak specs (RPS-2865, ui-cloud/sso).
test.describe('SSO-03 single sign-on with Keycloak', { tag: ['@sso', '@cloud-skip'] }, () => {
  test.describe.configure({ mode: 'serial' });

  // Built on first use, never while Playwright collects the file (a run without the overlay must still list it).
  let admin: KeycloakAdmin | undefined;
  const keycloak = (): KeycloakAdmin => (admin ??= new KeycloakAdmin());
  const keycloakUsers: KeycloakUser[] = [];
  const samlClients: string[] = [];

  /** A Keycloak user named after a username the seeder reserved, at `domain`, in `groups`. */
  async function keycloakUser(
    seeder: Seeder,
    groups: string[] = [],
    domain = ALLOWED_DOMAIN,
    username = seeder.reserveUsername(),
  ): Promise<KeycloakUser> {
    const user = await keycloak().createUser(
      username,
      `${username}@${domain}`,
      runPassword(seeder.runId),
      groups,
    );
    keycloakUsers.push(user);
    return user;
  }

  /** The OIDC connection with the allowed domain, written through the API. */
  async function oidcConnection(
    admin: UiSession,
    form: Record<string, unknown> = {},
  ): Promise<void> {
    await apiOk(admin, 'PUT', CONNECTION, {
      protocol: 'OIDC',
      enabled: true,
      requireSso: false,
      issuer: keycloakIssuer(),
      clientId: KEYCLOAK_OIDC_CLIENT_ID,
      clientSecret: KEYCLOAK_OIDC_CLIENT_SECRET,
      groupsClaim: 'groups',
      allowedDomains: [ALLOWED_DOMAIN],
      ...form,
    });
  }

  async function findUser(admin: UiSession, username: string): Promise<UserItem | undefined> {
    const body = await apiOk(admin, 'GET', `/api/users?q=${encodeURIComponent(username)}&size=100`);
    return rowsOf<UserItem>(body).find((u) => u.username === username);
  }

  async function teamMembers(admin: UiSession, team: string): Promise<string[]> {
    const body = await apiOk(admin, 'GET', `/api/teams/${team}/members?size=100`);
    return rowsOf<{ username: string }>(body).map((m) => m.username);
  }

  /** A team named after the test's run; the caller deletes it. */
  async function createTeam(admin: UiSession, seeder: Seeder, what: string): Promise<string> {
    const created = await apiOk<{ slug: string }>(admin, 'POST', '/api/teams', {
      name: `e2e-${seeder.runId}-${what}`,
    });
    return created.slug;
  }

  async function deleteRules(admin: UiSession): Promise<void> {
    const rules = rowsOf<{ id: string }>(await apiOk(admin, 'GET', RULES));
    for (const rule of rules) {
      await api(admin, 'DELETE', `${RULES}/${rule.id}`);
    }
  }

  async function loginMethods(admin: UiSession, username: string): Promise<unknown[]> {
    const body = await apiOk(
      admin,
      'GET',
      `/api/audit-events?action=auth.login&actorName=${encodeURIComponent(username)}&size=20`,
    );
    return rowsOf<AuditItem>(body)
      .filter((e) => e.outcome === 'SUCCESS')
      .map((e) => e.details?.method);
  }

  test.afterEach(async () => {
    for (const user of keycloakUsers.splice(0)) {
      await keycloak().deleteUser(user.id);
    }
    for (const client of samlClients.splice(0)) {
      await keycloak().deleteClient(client);
    }
  });

  test.afterAll(async () => {
    const admin = await loginSession(env.adminUsername, env.adminPassword);
    await api(admin, 'DELETE', CONNECTION);
  });

  test('SSO-03-A an ADMIN sets up OIDC with an allowed domain, and a user of the domain gets a USER account', async ({
    adminPage,
    adminSession,
    openUiPage,
    seeder,
  }) => {
    // A connection a crashed run left behind would make the page say "Enabled" at once.
    await api(adminSession, 'DELETE', CONNECTION);

    await adminPage.goto('/users/sso');
    await expect(adminPage.getByTestId('sso-state')).toHaveText('Not set up');
    await adminPage.getByTestId('sso-issuer').fill(keycloakIssuer());
    await adminPage.getByTestId('sso-client-id').fill(KEYCLOAK_OIDC_CLIENT_ID);
    await adminPage.getByTestId('sso-client-secret').fill(KEYCLOAK_OIDC_CLIENT_SECRET);
    await adminPage.getByTestId('sso-groups-claim').fill('groups');
    await adminPage.getByTestId('sso-domain-input').fill(ALLOWED_DOMAIN);
    await adminPage.getByTestId('sso-domain-add').click();
    await expect(adminPage.getByTestId('sso-domain-name')).toHaveText([ALLOWED_DOMAIN]);
    await adminPage.getByTestId('sso-save').click();
    await expect(adminPage.getByTestId('sso-state')).toHaveText('Enabled');
    await expect(adminPage.getByTestId('sso-client-secret-state')).toBeVisible();

    const user = await keycloakUser(seeder);
    const page = await openUiPage();
    const session = await signInWithSso(page, user);
    expect(session.username).toBe(user.username);
    await seeder.adoptUserByUsername(user.username);

    const made = await findUser(adminSession, user.username);
    expect(made?.role).toBe('USER');
    expect(made?.ssoManaged).toBe(true);
    expect((await api(session, 'GET', '/api/profile')).status).toBe(200);
    expect(await loginMethods(adminSession, user.username)).toContain('oidc');
  });

  test('SSO-03-B a user outside the allowed domains is refused with ssoDomainNotAllowed', async ({
    adminSession,
    openUiPage,
    seeder,
  }) => {
    await oidcConnection(adminSession);
    const outsider = await keycloakUser(seeder, [], OTHER_DOMAIN);

    const page = await openUiPage();
    await startSsoSignIn(page, outsider);
    await waitForPanel(page, (url) => url.pathname.startsWith('/sso/callback'));
    expect(new URL(page.url()).searchParams.get('error')).toBe(ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED);
    await expect(page.getByTestId('sso-callback-error-title')).toHaveText(
      'Your e-mail domain is not allowed',
    );
    expect(await findUser(adminSession, outsider.username)).toBeUndefined();
  });

  test('SSO-03-C group rules add a team and the ADMIN role, and leaving the groups removes them at the next sign-in', async ({
    adminSession,
    openUiPage,
    seeder,
  }) => {
    await oidcConnection(adminSession);
    const team = await createTeam(adminSession, seeder, 'devs');
    try {
      await apiOk(adminSession, 'POST', RULES, { group: KEYCLOAK_GROUP_DEV, team });
      await apiOk(adminSession, 'POST', RULES, { group: KEYCLOAK_GROUP_OPS, role: 'ADMIN' });

      const user = await keycloakUser(seeder, [KEYCLOAK_GROUP_DEV, KEYCLOAK_GROUP_OPS]);
      const first = await signInWithSso(await openUiPage(), user);
      await seeder.adoptUserByUsername(user.username);
      expect(await teamMembers(adminSession, team)).toContain(user.username);
      expect((await findUser(adminSession, user.username))?.role).toBe('ADMIN');
      // The tokens of that sign-in carry the role: the user list is an ADMIN route.
      expect((await api(first, 'GET', '/api/users?size=1')).status).toBe(200);

      await keycloak().removeFromGroup(user.id, KEYCLOAK_GROUP_DEV);
      await keycloak().removeFromGroup(user.id, KEYCLOAK_GROUP_OPS);
      const second = await signInWithSso(await openUiPage(), user);
      expect(second.username).toBe(user.username);
      expect(await teamMembers(adminSession, team)).not.toContain(user.username);
      expect((await findUser(adminSession, user.username))?.role).toBe('USER');
      expect((await api(second, 'GET', '/api/users?size=1')).status).toBe(403);
    } finally {
      await deleteRules(adminSession);
      await api(adminSession, 'DELETE', `/api/teams/${team}`);
    }
  });

  test('SSO-03-D /cli/auth continues after an SSO sign-in', async ({
    adminSession,
    openUiPage,
    seeder,
  }) => {
    await oidcConnection(adminSession);
    const user = await keycloakUser(seeder);

    const page = await openUiPage();
    await page.goto('/cli/auth?scopes=repo%3Aread&state=e2e-sso');
    // The guard sends a signed-out person to the login page, which keeps where they were going.
    await expect(page.getByTestId('login-sso')).toBeVisible();
    await startSsoSignIn(page, user, '');
    await waitForPanel(page, (url) => url.pathname === '/cli/auth');
    await seeder.adoptUserByUsername(user.username);

    const cli = new CliAuthPage(page);
    await expect(cli.approval).toBeVisible();
    await expect(cli.account).toHaveText(user.username);
    expect(new URL(page.url()).searchParams.get('state')).toBe('e2e-sso');
  });

  test('SSO-03-E "require SSO" refuses the password and Basic password of a linked user, keeps its token and the local admin', async ({
    adminPage,
    adminSession,
    openUiPage,
    seeder,
  }) => {
    await oidcConnection(adminSession);
    // A user with a password whose username the IdP's person also has: the sign-in asks for the password once and
    // links them (decision 6), so the connection manages a user that has a password.
    const local = await seeder.createUser();
    const user = await keycloakUser(seeder, [], ALLOWED_DOMAIN, local.username);
    const repo = await seeder.createRepo(RepoType.MAVEN, { privateRepo: true });
    const team = await createTeam(adminSession, seeder, 'readers');

    try {
      const page = await openUiPage();
      await startSsoSignIn(page, user);
      await waitForPanel(page, (url) => url.pathname.startsWith('/sso/callback'));
      await expect(page.getByTestId('sso-callback-link')).toBeVisible();
      await page.getByTestId('sso-callback-link-continue').click();
      await new LoginPage(page).login(local.username, local.password);
      await waitForPanel(
        page,
        (url) => !url.pathname.startsWith('/sso/') && !url.pathname.startsWith('/login'),
      );
      await expect
        .poll(async () => (await findUser(adminSession, local.username))?.ssoManaged)
        .toBe(true);

      // The user reads the private repository through a team, with its password and with a token.
      await apiOk(adminSession, 'PUT', `/api/teams/${team}/all-repos`, { permission: 'READ' });
      await apiOk(adminSession, 'PUT', `/api/teams/${team}/members/${local.username}`);
      const session = await readSession(page);
      const created = await apiOk<{ token: string }>(
        session,
        'POST',
        '/api/profile/access-tokens',
        {
          name: `e2e-${seeder.runId}-sso`,
          scopes: ['repo:read'],
        },
      );
      const metadata = repoUrl(repo.name, 'com/acme/lib/maven-metadata.xml');
      const read = (authorization: string): Promise<number> =>
        fetch(metadata, { headers: { Authorization: authorization } }).then((r) => r.status);
      const passwordBasic = basic(local.username, local.password);
      const tokenBasic = basic(local.username, created.token);
      expect(REFUSED).not.toContain(await read(passwordBasic));
      expect(REFUSED).not.toContain(await read(tokenBasic));

      // The ADMIN requires SSO on the page, behind the break-glass confirmation.
      await adminPage.goto('/users/sso');
      await adminPage.getByTestId('sso-require-on').click();
      await adminPage.getByTestId('danger-modal-confirm').click();
      await expect(adminPage.getByTestId('sso-require-state')).toHaveText('Required');

      // The password no longer works: not the panel login, not the Basic password of a client.
      const login = await fetch(`${env.apiBaseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username: local.username, password: local.password }),
      });
      expect(login.status).toBe(403);
      expect(await codeOf(login)).toBe(ERROR_CODES.SSO_REQUIRED);
      expect(REFUSED).toContain(await read(passwordBasic));

      // The token still reads, and still answers the panel.
      expect(REFUSED).not.toContain(await read(tokenBasic));
      expect(
        (await api(`Bearer ${created.token}`, 'GET', '/api/profile/access-tokens/current')).status,
      ).toBe(200);

      // Break-glass: the local ADMIN signs in with its password on the login form.
      const breakGlass = await openUiPage();
      const loginPage = new LoginPage(breakGlass);
      await loginPage.goto();
      await loginPage.login(env.adminUsername, env.adminPassword);
      await waitForPanel(breakGlass, (url) => !url.pathname.startsWith('/login'));
      expect((await readSession(breakGlass)).username).toBe(env.adminUsername);
    } finally {
      // The whole form: a partial one is a validationError that would hide the failure of the test.
      await oidcConnection(adminSession);
      await api(adminSession, 'DELETE', `/api/teams/${team}`);
    }
  });

  test('SSO-03-F suspension ends the session and refuses the next sign-in', async ({
    adminSession,
    openUiPage,
    pageErrors,
    seeder,
  }) => {
    pageErrors.allow(
      /Session expired, please log in again/,
      'SSO-03-F: the suspension ends the session on purpose',
    );
    await oidcConnection(adminSession);
    const user = await keycloakUser(seeder);
    const page = await openUiPage();
    const session = await signInWithSso(page, user);
    const userId = await seeder.adoptUserByUsername(user.username);
    expect((await api(session, 'GET', '/api/profile')).status).toBe(200);

    await apiOk(adminSession, 'POST', `/api/users/${userId}/actions/suspend`);
    expect((await api(session, 'GET', '/api/profile')).status).toBe(401);
    // The refresh token of that session is ended too.
    const refreshed = await fetch(`${env.apiBaseUrl}/api/auth/tokens/refresh`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refreshToken: session.refreshToken }),
    });
    expect(refreshed.status).toBe(401);

    const again = await openUiPage();
    await startSsoSignIn(again, user);
    await waitForPanel(again, (url) => url.pathname.startsWith('/sso/callback'));
    expect(new URL(again.url()).searchParams.get('error')).toBe(ERROR_CODES.SSO_ACCOUNT_SUSPENDED);
    await expect(again.getByTestId('sso-callback-error-title')).toHaveText(
      'Your account is suspended',
    );
  });

  test('SSO-03-G the same sign-in over SAML', async ({ adminSession, openUiPage, seeder }) => {
    // The SP's entity id and ACS are built from the address the browser reaches Repsy at.
    const baseUrl = new URL(target.ui.frontendBaseUrl()).origin;
    samlClients.push(await keycloak().createSamlClient(baseUrl));
    await apiOk(adminSession, 'PUT', CONNECTION, {
      protocol: 'SAML',
      enabled: true,
      requireSso: false,
      idpMetadataUrl: keycloakSamlMetadataUrl(),
      groupsAttribute: 'groups',
      allowedDomains: [ALLOWED_DOMAIN],
    });
    const team = await createTeam(adminSession, seeder, 'ops');
    try {
      await apiOk(adminSession, 'POST', RULES, { group: KEYCLOAK_GROUP_OPS, team });
      const user = await keycloakUser(seeder, [KEYCLOAK_GROUP_OPS]);
      const session = await signInWithSso(await openUiPage(), user);
      expect(session.username).toBe(user.username);
      await seeder.adoptUserByUsername(user.username);

      const made = await findUser(adminSession, user.username);
      expect(made?.role).toBe('USER');
      expect(made?.ssoManaged).toBe(true);
      expect(await teamMembers(adminSession, team)).toContain(user.username);
      expect(await loginMethods(adminSession, user.username)).toContain('saml');
    } finally {
      await deleteRules(adminSession);
      await api(adminSession, 'DELETE', `/api/teams/${team}`);
    }
  });
});
