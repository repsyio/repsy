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

import { SsoConnectionForm, SsoConnectionInfo, SsoProtocol } from '../../../../../generated/api';
import { FREE_MAIL_DOMAINS } from '../constants/free-mail-domains';

/** The path of the backend the identity provider sends the browser back to after an OIDC sign-in (RPS-2931). */
export const OIDC_CALLBACK_PATH = '/api/auth/sso/oidc/callback';

/** The most allowed domains a connection holds (`SsoConnectionForm.allowedDomains`, `maxItems`). */
export const MAX_ALLOWED_DOMAINS = 50;

/** How the ADMIN gives Repsy the SAML identity provider: its metadata URL, or the three fields. */
export type IdpSource = 'url' | 'manual';

/** The fields of the connection form; the client secret is write-only. */
export interface SsoConnectionDraft {
  protocol: SsoProtocol;
  enabled: boolean;
  issuer: string;
  clientId: string;
  clientSecret: string;
  scopes: string;
  groupsClaim: string;
  idpSource: IdpSource;
  idpMetadataUrl: string;
  idpEntityId: string;
  idpSsoUrl: string;
  idpCertificates: string;
  groupsAttribute: string;
  allowedDomains: string[];
}

/** An empty form: a new connection is OIDC and enabled, open to every user of the identity provider. */
export function emptyDraft(): SsoConnectionDraft {
  return {
    protocol: SsoProtocol.Oidc,
    enabled: true,
    issuer: '',
    clientId: '',
    clientSecret: '',
    scopes: '',
    groupsClaim: '',
    idpSource: 'url',
    idpMetadataUrl: '',
    idpEntityId: '',
    idpSsoUrl: '',
    idpCertificates: '',
    groupsAttribute: '',
    allowedDomains: [],
  };
}

/** The form of a stored connection. The client secret stays empty: the API never returns it. */
export function draftOf(info: SsoConnectionInfo): SsoConnectionDraft {
  return {
    ...emptyDraft(),
    protocol: info.protocol,
    enabled: info.enabled,
    issuer: info.issuer ?? '',
    clientId: info.clientId ?? '',
    scopes: info.scopes ?? '',
    groupsClaim: info.groupsClaim ?? '',
    idpSource: !info.idpMetadataUrl && info.idpEntityId ? 'manual' : 'url',
    idpMetadataUrl: info.idpMetadataUrl ?? '',
    idpEntityId: info.idpEntityId ?? '',
    idpSsoUrl: info.idpSsoUrl ?? '',
    idpCertificates: info.idpCertificates ?? '',
    groupsAttribute: info.groupsAttribute ?? '',
    allowedDomains: [...info.allowedDomains],
  };
}

const blankToUndefined = (value: string): string | undefined => value.trim() || undefined;

/**
 * The request body of `draft`: only the fields of its protocol, and of SAML only the identity provider source picked.
 * An empty client secret is left out, which keeps the stored one. `requireSso` is never sent, so the stored value is
 * kept.
 */
export function formOf(draft: SsoConnectionDraft): SsoConnectionForm {
  const form: SsoConnectionForm = {
    protocol: draft.protocol,
    enabled: draft.enabled,
    allowedDomains: [...draft.allowedDomains],
  };
  if (draft.protocol === SsoProtocol.Oidc) {
    return {
      ...form,
      issuer: blankToUndefined(draft.issuer),
      clientId: blankToUndefined(draft.clientId),
      clientSecret: draft.clientSecret || undefined,
      scopes: blankToUndefined(draft.scopes),
      groupsClaim: blankToUndefined(draft.groupsClaim),
    };
  }
  const saml: SsoConnectionForm = { ...form, groupsAttribute: blankToUndefined(draft.groupsAttribute) };
  if (draft.idpSource === 'url') {
    return { ...saml, idpMetadataUrl: blankToUndefined(draft.idpMetadataUrl) };
  }
  return {
    ...saml,
    idpEntityId: blankToUndefined(draft.idpEntityId),
    idpSsoUrl: blankToUndefined(draft.idpSsoUrl),
    idpCertificates: blankToUndefined(draft.idpCertificates),
  };
}

/**
 * The domain typed into the chip input, as the backend stores it: trimmed, lower case, without a leading `@` or a
 * trailing dot. Whether it is a valid host name is left to the backend (400 `validationError`).
 */
export function normalizeDomain(value: string): string {
  return value.trim().toLowerCase().replace(/^@/, '').replace(/\.$/, '');
}

/** Whether `domain` is a public mail service anyone can get an address at. */
export function isFreeMailDomain(domain: string): boolean {
  return FREE_MAIL_DOMAINS.includes(normalizeDomain(domain));
}

/**
 * The redirect URI to register at the identity provider: the callback path on the address the API is reached at.
 * `apiBaseUrl` is absolute, or empty when the panel and the API share an origin.
 */
export function oidcRedirectUriOf(apiBaseUrl: string, origin: string): string {
  return new URL(OIDC_CALLBACK_PATH, apiBaseUrl || origin).toString();
}
