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

import { SsoConnectionInfo, SsoProtocol } from '../../../../../generated/api';
import {
  draftOf,
  emptyDraft,
  formOf,
  isFreeMailDomain,
  normalizeDomain,
  oidcRedirectUriOf,
} from './sso-connection.utils';

const INFO: SsoConnectionInfo = {
  id: '0193c1a0-0000-7000-8000-000000000001',
  protocol: SsoProtocol.Oidc,
  enabled: true,
  requireSso: true,
  issuer: 'https://idp.example.com',
  clientId: 'repsy',
  clientSecretSet: true,
  scopes: 'groups',
  allowedDomains: ['example.com'],
  createdAt: '2026-12-18T10:00:00Z',
  updatedAt: '2026-12-18T10:00:00Z',
};

describe('sso-connection utils', () => {
  it('starts a new connection as an enabled OIDC one open to everyone', () => {
    expect(emptyDraft()).toEqual(
      jasmine.objectContaining({ protocol: SsoProtocol.Oidc, enabled: true, allowedDomains: [] }),
    );
  });

  it('never fills the client secret from a stored connection', () => {
    const draft = draftOf(INFO);

    expect(draft.clientSecret).toBe('');
    expect(draft.issuer).toBe('https://idp.example.com');
    expect(draft.allowedDomains).toEqual(['example.com']);
  });

  it('copies the allowed domains, so editing the form leaves the stored connection alone', () => {
    const draft = draftOf(INFO);
    draft.allowedDomains.push('other.com');

    expect(INFO.allowedDomains).toEqual(['example.com']);
  });

  it('reads a SAML connection without a metadata URL as entered by hand', () => {
    const draft = draftOf({ ...INFO, protocol: SsoProtocol.Saml, idpEntityId: 'urn:idp', idpMetadataUrl: undefined });

    expect(draft.idpSource).toBe('manual');
  });

  it('sends only the OIDC fields, keeps the stored secret when none is typed and never sends requireSso', () => {
    const form = formOf({ ...draftOf(INFO), idpEntityId: 'urn:idp', groupsAttribute: 'groups' });

    expect(form).toEqual({
      protocol: SsoProtocol.Oidc,
      enabled: true,
      allowedDomains: ['example.com'],
      issuer: 'https://idp.example.com',
      clientId: 'repsy',
      clientSecret: undefined,
      scopes: 'groups',
      groupsClaim: undefined,
    });
  });

  it('sends a typed client secret as it is', () => {
    expect(formOf({ ...draftOf(INFO), clientSecret: ' s3cret ' }).clientSecret).toBe(' s3cret ');
  });

  it('sends the metadata URL of a SAML connection read from its metadata', () => {
    const form = formOf({
      ...emptyDraft(),
      protocol: SsoProtocol.Saml,
      idpMetadataUrl: ' https://idp.example.com/metadata ',
      idpEntityId: 'urn:ignored',
    });

    expect(form).toEqual({
      protocol: SsoProtocol.Saml,
      enabled: true,
      allowedDomains: [],
      groupsAttribute: undefined,
      idpMetadataUrl: 'https://idp.example.com/metadata',
    });
  });

  it('sends the three identity provider fields of a SAML connection entered by hand', () => {
    const form = formOf({
      ...emptyDraft(),
      protocol: SsoProtocol.Saml,
      idpSource: 'manual',
      idpMetadataUrl: 'https://ignored',
      idpEntityId: 'urn:idp',
      idpSsoUrl: 'https://idp.example.com/sso',
      idpCertificates: '-----BEGIN CERTIFICATE-----',
      groupsAttribute: 'memberOf',
    });

    expect(form.idpMetadataUrl).toBeUndefined();
    expect(form.idpEntityId).toBe('urn:idp');
    expect(form.idpSsoUrl).toBe('https://idp.example.com/sso');
    expect(form.idpCertificates).toBe('-----BEGIN CERTIFICATE-----');
    expect(form.groupsAttribute).toBe('memberOf');
  });

  it('stores a domain trimmed, in lower case, without a leading @ or a trailing dot', () => {
    expect(normalizeDomain('  @Example.COM. ')).toBe('example.com');
  });

  it('knows the public mail services in any case', () => {
    expect(isFreeMailDomain('Gmail.com')).toBeTrue();
    expect(isFreeMailDomain('example.com')).toBeFalse();
  });

  it('puts the redirect URI on the API address, or on the panel when they share one', () => {
    expect(oidcRedirectUriOf('https://api.repsy.local', 'https://repsy.local')).toBe(
      'https://api.repsy.local/api/auth/sso/oidc/callback',
    );
    expect(oidcRedirectUriOf('', 'https://repsy.local')).toBe('https://repsy.local/api/auth/sso/oidc/callback');
  });
});
