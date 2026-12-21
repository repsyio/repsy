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
 * RPS-2936: the Keycloak of the SSO overlay (`./run.sh local up --sso`, realm `repsy-e2e`, README.md "SSO leg"),
 * ported from Repsy Cloud's RPS-2865 helper. The browser and Repsy reach it as `keycloak.localhost` (the issuer both
 * see); this module calls its admin API from Node at `localhost`, because a runner's resolver knows no `*.localhost`.
 * Both on `REPSY_E2E_KEYCLOAK_PORT`, which run.sh derives from the port offset. Every user and SAML client a spec
 * makes is its own, and the spec deletes them.
 */
export const KEYCLOAK_REALM = 'repsy-e2e';
/** The confidential OIDC client of `sso/realm-repsy-e2e.json`. */
export const KEYCLOAK_OIDC_CLIENT_ID = 'repsy';
export const KEYCLOAK_OIDC_CLIENT_SECRET = 'repsy-e2e-oidc-secret';
/** The groups of the realm. */
export const KEYCLOAK_GROUP_DEV = 'dev';
export const KEYCLOAK_GROUP_OPS = 'ops';

/** The name the browser and Repsy know Keycloak by. */
export const KEYCLOAK_HOSTNAME = 'keycloak.localhost';

function keycloakPort(): string {
  return process.env.REPSY_E2E_KEYCLOAK_PORT || '8380';
}

/** The address the browser and Repsy know Keycloak by. */
export function keycloakUrl(): string {
  return `http://${KEYCLOAK_HOSTNAME}:${keycloakPort()}`;
}

/** The OIDC issuer of the realm, as the connection form takes it. */
export function keycloakIssuer(): string {
  return `${keycloakUrl()}/realms/${KEYCLOAK_REALM}`;
}

/** The SAML metadata of the realm, as the connection form takes it. */
export function keycloakSamlMetadataUrl(): string {
  return `${keycloakIssuer()}/protocol/saml/descriptor`;
}

export interface KeycloakUser {
  id: string;
  username: string;
  email: string;
  password: string;
}

/** The admin API of the realm, signed as the bootstrap admin of the master realm. */
export class KeycloakAdmin {
  private token = '';

  private readonly base = `http://localhost:${keycloakPort()}`;

  private async authorize(): Promise<void> {
    const response = await fetch(`${this.base}/realms/master/protocol/openid-connect/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'password',
        client_id: 'admin-cli',
        username: 'admin',
        password: 'admin',
      }),
    });
    if (!response.ok) {
      throw new Error(
        `Keycloak refused the admin sign-in: ${response.status} ${await response.text()}`,
      );
    }
    this.token = ((await response.json()) as { access_token: string }).access_token;
  }

  private async call(method: string, path: string, body?: unknown): Promise<Response> {
    if (!this.token) {
      await this.authorize();
    }
    let response = await this.send(method, path, body);
    if (response.status === 401) {
      // The admin token lives a minute: a long spec outlives it.
      await this.authorize();
      response = await this.send(method, path, body);
    }
    if (!response.ok) {
      throw new Error(`Keycloak ${method} ${path}: ${response.status} ${await response.text()}`);
    }
    return response;
  }

  private send(method: string, path: string, body?: unknown): Promise<Response> {
    return fetch(`${this.base}/admin/realms/${KEYCLOAK_REALM}${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${this.token}`,
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  }

  /** A user that can sign in at once (verified address, no required action), in `groups`. */
  async createUser(
    username: string,
    email: string,
    password: string,
    groups: string[] = [],
  ): Promise<KeycloakUser> {
    const created = await this.call('POST', '/users', {
      username,
      email,
      firstName: 'E2e',
      lastName: username,
      enabled: true,
      emailVerified: true,
      credentials: [{ type: 'password', value: password, temporary: false }],
    });
    const id = (created.headers.get('Location') ?? '').split('/').pop() ?? '';
    for (const group of groups) {
      await this.addToGroup(id, group);
    }
    return { id, username, email, password };
  }

  async addToGroup(userId: string, group: string): Promise<void> {
    await this.call('PUT', `/users/${userId}/groups/${await this.groupId(group)}`);
  }

  async removeFromGroup(userId: string, group: string): Promise<void> {
    await this.call('DELETE', `/users/${userId}/groups/${await this.groupId(group)}`);
  }

  async deleteUser(userId: string): Promise<void> {
    await this.call('DELETE', `/users/${userId}`).catch(() => undefined);
  }

  /**
   * The SAML client of the instance reached at `baseUrl`: Repsy OS names its service provider
   * `<base>/api/auth/sso/saml/metadata` and takes the assertion at `<base>/api/auth/sso/saml/acs` (`SsoSamlService`).
   * The NameID is the address, the assertion is signed, and a `groups` attribute carries the groups.
   * Returns Keycloak's id of the client.
   */
  async createSamlClient(baseUrl: string): Promise<string> {
    const entityId = `${baseUrl}/api/auth/sso/saml/metadata`;
    const acs = `${baseUrl}/api/auth/sso/saml/acs`;
    // A client left behind by a crashed run would make the POST a 409.
    await this.deleteClientByClientId(entityId);
    const created = await this.call('POST', '/clients', {
      clientId: entityId,
      protocol: 'saml',
      enabled: true,
      frontchannelLogout: false,
      redirectUris: [acs],
      attributes: {
        saml_assertion_consumer_url_post: acs,
        'saml.assertion.signature': 'true',
        'saml.server.signature': 'true',
        'saml.client.signature': 'false',
        'saml.encrypt': 'false',
        'saml.signature.algorithm': 'RSA_SHA256',
        saml_name_id_format: 'email',
        'saml.force.name.id.format': 'true',
      },
      protocolMappers: [
        {
          name: 'email',
          protocol: 'saml',
          protocolMapper: 'saml-user-property-mapper',
          config: {
            'user.attribute': 'email',
            'attribute.name': 'email',
            'attribute.nameformat': 'Basic',
          },
        },
        {
          name: 'groups',
          protocol: 'saml',
          protocolMapper: 'saml-group-membership-mapper',
          config: {
            'attribute.name': 'groups',
            'full.path': 'false',
            single: 'false',
            'attribute.nameformat': 'Basic',
          },
        },
      ],
    });
    return (created.headers.get('Location') ?? '').split('/').pop() ?? '';
  }

  async deleteClient(id: string): Promise<void> {
    await this.call('DELETE', `/clients/${id}`).catch(() => undefined);
  }

  private async deleteClientByClientId(clientId: string): Promise<void> {
    const found = (await (
      await this.call('GET', `/clients?clientId=${encodeURIComponent(clientId)}`)
    ).json()) as { id: string }[];
    for (const client of found) {
      await this.deleteClient(client.id);
    }
  }

  private async groupId(name: string): Promise<string> {
    const groups = (await (
      await this.call('GET', `/groups?search=${encodeURIComponent(name)}&exact=true`)
    ).json()) as { id: string; name: string }[];
    const group = groups.find((g) => g.name === name);
    if (!group) {
      throw new Error(`the realm ${KEYCLOAK_REALM} has no group ${name}`);
    }
    return group.id;
  }
}
