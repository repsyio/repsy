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

/** What the panel tells a person whose SSO sign-in failed (RPS-2935; the OS wording of Repsy Cloud's RPS-2864). */
export interface SsoMessage {
  title: string;
  text: string;
}

const START_AGAIN = 'Start "Sign in with SSO" again.';

const MESSAGES: Record<string, SsoMessage> = {
  [ERROR_CODES.SSO_NOT_CONFIGURED]: {
    title: 'Single sign-on is not set up',
    text: 'This instance has no single sign-on connection. Sign in with your password, or ask an administrator.',
  },
  [ERROR_CODES.SSO_CONNECTION_DISABLED]: {
    title: 'Single sign-on is turned off',
    text: 'An administrator turned the single sign-on of this instance off. Sign in with your password, or ask them.',
  },
  [ERROR_CODES.SSO_DOMAIN_NOT_ALLOWED]: {
    title: 'Your e-mail domain is not allowed',
    text: 'This instance lets in only some e-mail domains through single sign-on, and yours is not one of them. Ask an administrator.',
  },
  [ERROR_CODES.SSO_EMAIL_NOT_VERIFIED]: {
    title: 'Your e-mail is not verified',
    text: 'Your identity provider did not confirm your e-mail address. Ask the administrator of your identity provider.',
  },
  // RPS-2933: answered once an instance requires SSO.
  [ERROR_CODES.SSO_REQUIRED]: {
    title: 'Single sign-on is required',
    text: 'This instance requires single sign-on. Use "Sign in with SSO".',
  },
  // RPS-2933: answered for a managed user an administrator suspended.
  [ERROR_CODES.SSO_ACCOUNT_SUSPENDED]: {
    title: 'Your account is suspended',
    text: 'An administrator suspended your account. Ask them to reactivate it.',
  },
  [ERROR_CODES.SSO_LINK_INVALID]: {
    title: 'The link has expired',
    text: `The link to your account is no longer valid, or you signed in to another account. ${START_AGAIN}`,
  },
  [ERROR_CODES.SSO_HANDOFF_INVALID]: {
    title: 'The sign-in has expired',
    text: `The sign-in took too long or was already used. ${START_AGAIN}`,
  },
  [ERROR_CODES.SSO_STATE_INVALID]: {
    title: 'The sign-in has expired',
    text: `The sign-in took longer than 10 minutes, or was started in another browser. ${START_AGAIN}`,
  },
  [ERROR_CODES.SSO_TOKEN_INVALID]: {
    title: 'The identity provider was not trusted',
    text: 'The answer of your identity provider could not be verified. Try again; if it keeps failing, ask an administrator to check the connection.',
  },
  [ERROR_CODES.SSO_IDP_METADATA_INVALID]: {
    title: 'The identity provider could not be read',
    text: 'The settings of your identity provider could not be read. Ask an administrator to check the connection.',
  },
  [ERROR_CODES.USERNAME_IN_USE]: {
    title: 'No username was free',
    text: 'Repsy could not find a free username for your account. Ask an administrator.',
  },
};

const FALLBACK: SsoMessage = {
  title: 'The sign-in did not work',
  text: 'Your identity provider did not complete the sign-in. Try again in a moment.',
};

/** The message of `code`; a generic "try again" for an identity provider error (`ssoIdpError`) and anything unknown. */
export function ssoMessageOf(code: string | null | undefined): SsoMessage {
  return (code && MESSAGES[code]) || FALLBACK;
}
