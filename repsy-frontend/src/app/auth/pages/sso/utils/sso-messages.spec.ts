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

import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { ssoMessageOf } from './sso-messages';

describe('ssoMessageOf', () => {
  it('explains every code the SSO sign-in answers in words of its own', () => {
    const codes = [
      ERROR_CODES.SSO_NOT_CONFIGURED,
      ERROR_CODES.SSO_CONNECTION_DISABLED,
      ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED,
      ERROR_CODES.SSO_EMAIL_NOT_VERIFIED,
      ERROR_CODES.SSO_REQUIRED,
      ERROR_CODES.SSO_ACCOUNT_SUSPENDED,
      ERROR_CODES.SSO_LINK_INVALID,
      ERROR_CODES.SSO_HANDOFF_INVALID,
      ERROR_CODES.SSO_STATE_INVALID,
      ERROR_CODES.SSO_TOKEN_INVALID,
      ERROR_CODES.SSO_IDP_METADATA_INVALID,
      ERROR_CODES.USERNAME_IN_USE,
    ];
    const fallback = ssoMessageOf(null);

    for (const code of codes) {
      expect(ssoMessageOf(code)).withContext(code).not.toEqual(fallback);
    }
  });

  it('tells a person outside the allowed domains to ask an administrator', () => {
    expect(ssoMessageOf(ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED)).toEqual({
      title: 'Your e-mail domain is not allowed',
      text: jasmine.stringContaining('Ask an administrator') as unknown as string,
    });
  });

  it('asks to try again for an identity provider error, an unknown code and no code', () => {
    expect(ssoMessageOf(ERROR_CODES.SSO_IDP_ERROR).title).toBe('The sign-in did not work');
    expect(ssoMessageOf('somethingNew').title).toBe('The sign-in did not work');
    expect(ssoMessageOf(undefined).title).toBe('The sign-in did not work');
  });
});
