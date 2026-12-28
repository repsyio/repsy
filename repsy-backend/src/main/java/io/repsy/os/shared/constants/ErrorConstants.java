/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.os.shared.constants;

import io.repsy.libs.proxy.http.OutboundUrlValidator;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The error codes only the panel and the backend emit. The codes the protocol libraries and the
 * shared backend code emit are in {@code ProtocolErrorCodes}. The strings are the wire contract;
 * see {@code ErrorConstantsTest}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErrorConstants {

  public static final String ACCESS_TOKEN_EXPIRATION_IN_PAST = "accessTokenExpirationInPast";
  public static final String ACCESS_TOKEN_EXPIRATION_TOO_LATE = "accessTokenExpirationTooLate";
  public static final String ACCESS_TOKEN_LIMIT_REACHED = "accessTokenLimitReached";
  public static final String ACCESS_TOKEN_NAME_IN_USE = "accessTokenNameInUse";
  public static final String ACCESS_TOKEN_NOT_FOUND = "accessTokenNotFound";
  public static final String CACHE_NOT_ENABLED = "cacheNotEnabled";
  public static final String CONNECTOR_REDIRECT_URI_NOT_REGISTERED =
      "connectorRedirectUriNotRegistered";
  public static final String CONNECTOR_TOKEN_LIMIT_REACHED = "connectorTokenLimitReached";
  public static final String CANNOT_DELETE_LAST_ADMIN_USER = "cannotDeleteLastAdminUser";
  public static final String CANNOT_DEMOTE_LAST_ADMIN_USER = "cannotDemoteLastAdminUser";
  public static final String DATABASE_BACKUP_DISABLED = "databaseBackupDisabled";
  public static final String DATABASE_BACKUP_RUNNING = "databaseBackupRunning";
  public static final String DIGEST_ONLY_PULL_UNSUPPORTED = "digestOnlyPullUnsupported";
  public static final String DOWNLOAD_TOKEN_EXPIRED = "downloadTokenExpired";
  public static final String INVALID_AUTH_TYPE = "invalidAuthType";
  public static final String INVALID_CONNECTOR_CODE = "invalidConnectorCode";
  public static final String INVALID_CREDENTIALS = "invalidCredentials";
  public static final String INVALID_OUTBOUND_URL = OutboundUrlValidator.INVALID_URL;
  public static final String NOT_AN_ACCESS_TOKEN = "notAnAccessToken";
  public static final String NOT_A_CONNECTOR_TOKEN = "notAConnectorToken";
  public static final String OUTBOUND_URL_NOT_ALLOWED = OutboundUrlValidator.NOT_ALLOWED;
  public static final String PGP_SETTINGS_UNSUPPORTED = "pgpSettingsUnsupported";
  public static final String PROXY_CREDENTIALS_REQUIRED = "proxyCredentialsRequired";
  public static final String PROXY_ENCRYPT_KEY_NOT_CONFIGURED = "proxyEncryptKeyNotConfigured";
  public static final String PROXY_EXISTS = "proxyExists";
  public static final String PROXY_NOT_FOUND = "proxyNotFound";
  public static final String PROXY_UNSUPPORTED = "proxyUnsupported";
  public static final String REFRESH_TOKEN_EXPIRED = "refreshTokenExpired";
  public static final String RELEASES_SNAPSHOTS_UNSUPPORTED = "releasesSnapshotsUnsupported";
  public static final String REPO_EXISTS = "repoExists";
  public static final String REPO_NAME_RESERVED = "repoNameReserved";
  public static final String SESSION_EXPIRED = "sessionExpired";
  public static final String SSO_ACCESS_RULE_EXISTS = "ssoAccessRuleExists";
  public static final String SSO_ACCESS_RULE_LIMIT_REACHED = "ssoAccessRuleLimitReached";
  public static final String SSO_ACCESS_RULE_NOT_FOUND = "ssoAccessRuleNotFound";
  public static final String SSO_CONNECTION_EXISTS = "ssoConnectionExists";
  public static final String SSO_CONNECTION_NOT_FOUND = "ssoConnectionNotFound";
  public static final String SSO_DISABLED_BY_ENVIRONMENT = "ssoDisabledByEnvironment";
  public static final String SSO_ENCRYPT_KEY_NOT_CONFIGURED = "ssoEncryptKeyNotConfigured";
  public static final String SSO_SAML_NOT_CONFIGURED = "ssoSamlNotConfigured";
  public static final String STORAGE_ENCRYPTION_DISABLED = "storageEncryptionDisabled";
  public static final String STORAGE_KEY_ROTATION_NOT_PENDING = "storageKeyRotationNotPending";
  public static final String STORAGE_KEY_ROTATION_PENDING = "storageKeyRotationPending";
  public static final String STORAGE_MASTER_KEY_EXISTS = "storageMasterKeyExists";
  public static final String STORAGE_MASTER_KEY_FROM_ENVIRONMENT =
      "storageMasterKeyFromEnvironment";
  public static final String STORAGE_RECOVERY_CHECKSUM_MISMATCH = "storageRecoveryChecksumMismatch";
  public static final String STORAGE_MIGRATION_NOT_RUNNING = "storageMigrationNotRunning";
  public static final String STORAGE_MIGRATION_RUNNING = "storageMigrationRunning";
  public static final String STORAGE_MIGRATION_UNAVAILABLE = "storageMigrationUnavailable";
  public static final String STORAGE_REKEY_RUNNING = "storageRekeyRunning";
  public static final String STORAGE_REPO_KEY_MISSING = "storageRepoKeyMissing";
  public static final String TEAM_EXISTS = "teamExists";
  public static final String TEAM_GRANT_NOT_FOUND = "teamGrantNotFound";
  public static final String TEAM_MEMBER_NOT_FOUND = "teamMemberNotFound";
  public static final String TEAM_NOT_FOUND = "teamNotFound";
  public static final String USERNAME_IN_USE = "usernameInUse";
  public static final String USER_NOT_FOUND = "userNotFound";
  public static final String VERSION_POLICY_EXEMPT_TAGS_INVALID = "versionPolicyExemptTagsInvalid";
  public static final String VERSION_POLICY_PATTERN_INVALID = "versionPolicyPatternInvalid";
}
