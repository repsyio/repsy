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
 * The stable `code` (Java `msgId`) an API error answers with. Each value is the spelling of the matching Java
 * error constant and is a client contract: never change a value here.
 */
export const ERROR_CODES = {
  ACCESS_DENIED: 'accessDenied',
  ACCESS_NOT_ALLOWED: 'accessNotAllowed',
  ACCESS_TOKEN_EXPIRATION_TOO_LATE: 'accessTokenExpirationTooLate',
  ACCESS_TOKEN_NAME_IN_USE: 'accessTokenNameInUse',
  DATABASE_BACKUP_DISABLED: 'databaseBackupDisabled',
  DATABASE_BACKUP_RUNNING: 'databaseBackupRunning',
  INVALID_CREDENTIALS: 'invalidCredentials',
  LOGIN_REQUIRED: 'loginRequired',
  REFRESH_TOKEN_EXPIRED: 'refreshTokenExpired',
  RESOURCE_BUSY: 'resourceBusy',
  SESSION_EXPIRED: 'sessionExpired',
  SSO_ACCESS_RULE_EXISTS: 'ssoAccessRuleExists',
  SSO_ACCESS_RULE_LIMIT_REACHED: 'ssoAccessRuleLimitReached',
  SSO_ACCESS_RULE_NOT_FOUND: 'ssoAccessRuleNotFound',
  SSO_ACCOUNT_SUSPENDED: 'ssoAccountSuspended',
  SSO_CONNECTION_DISABLED: 'ssoConnectionDisabled',
  SSO_CONNECTION_NOT_FOUND: 'ssoConnectionNotFound',
  SSO_DISABLED_BY_ENVIRONMENT: 'ssoDisabledByEnvironment',
  SSO_DOMAIN_NOT_ALLOWED: 'ssoDomainNotAllowed',
  SSO_EMAIL_NOT_VERIFIED: 'ssoEmailNotVerified',
  SSO_ENCRYPT_KEY_NOT_CONFIGURED: 'ssoEncryptKeyNotConfigured',
  SSO_HANDOFF_INVALID: 'ssoHandoffInvalid',
  SSO_IDP_ERROR: 'ssoIdpError',
  SSO_IDP_METADATA_INVALID: 'ssoIdpMetadataInvalid',
  SSO_LAST_LOCAL_ADMIN: 'ssoLastLocalAdmin',
  SSO_LINK_INVALID: 'ssoLinkInvalid',
  SSO_LINK_REQUIRED: 'ssoLinkRequired',
  SSO_MEMBER_NOT_MANAGED: 'ssoMemberNotManaged',
  SSO_NOT_CONFIGURED: 'ssoNotConfigured',
  SSO_REQUIRED: 'ssoRequired',
  SSO_SAML_NOT_CONFIGURED: 'ssoSamlNotConfigured',
  SSO_STATE_INVALID: 'ssoStateInvalid',
  SSO_TOKEN_INVALID: 'ssoTokenInvalid',
  STORAGE_ENCRYPTION_SETUP_REQUIRED: 'storageEncryptionSetupRequired',
  STORAGE_KEY_ROTATION_NOT_PENDING: 'storageKeyRotationNotPending',
  STORAGE_KEY_ROTATION_PENDING: 'storageKeyRotationPending',
  STORAGE_MASTER_KEY_EXISTS: 'storageMasterKeyExists',
  STORAGE_MASTER_KEY_FROM_ENVIRONMENT: 'storageMasterKeyFromEnvironment',
  STORAGE_MIGRATION_NOT_RUNNING: 'storageMigrationNotRunning',
  STORAGE_MIGRATION_RUNNING: 'storageMigrationRunning',
  STORAGE_MIGRATION_UNAVAILABLE: 'storageMigrationUnavailable',
  STORAGE_RECOVERY_CHECKSUM_MISMATCH: 'storageRecoveryChecksumMismatch',
  STORAGE_REKEY_RUNNING: 'storageRekeyRunning',
  STORAGE_REPO_KEY_MISSING: 'storageRepoKeyMissing',
  TEAM_NOT_FOUND: 'teamNotFound',
  USERNAME_IN_USE: 'usernameInUse',
} as const;
