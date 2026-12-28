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
package io.repsy.os.shared.audit.constants;

import io.repsy.protocols.shared.constants.ProtocolAuditActions;

/**
 * The codes of the recorded actions (RPS-2845). A code is a client contract, like an error code:
 * the panel, {@code rp} and exports read it, so it is never renamed or reused. A new action gets a
 * new code here and in the {@code AuditEventItem.action} enum of the spec.
 */
public final class AuditActions {

  public static final String AUTH_LOGIN = "auth.login";
  public static final String AUTH_LOGOUT = "auth.logout";
  public static final String AUTH_TOKEN_REFRESH = "auth.token-refresh";

  public static final String USER_CREATE = "user.create";
  public static final String USER_UPDATE = "user.update";
  public static final String USER_DELETE = "user.delete";
  public static final String USER_PASSWORD_RESET = "user.password-reset";
  public static final String USER_PASSWORD_CHANGE = "user.password-change";
  public static final String USER_USERNAME_CHANGE = "user.username-change";

  public static final String ACCESS_TOKEN_CREATE = "access-token.create";
  public static final String ACCESS_TOKEN_ROTATE = "access-token.rotate";
  public static final String ACCESS_TOKEN_REVOKE = "access-token.revoke";
  public static final String CONNECTOR_AUTHORIZE = "connector.authorize";
  public static final String CONNECTOR_REVOKE = "connector.revoke";

  public static final String DEPLOY_TOKEN_CREATE = "deploy-token.create";
  public static final String DEPLOY_TOKEN_ROTATE = "deploy-token.rotate";
  public static final String DEPLOY_TOKEN_REVOKE = "deploy-token.revoke";

  public static final String REPO_CREATE = "repo.create";
  public static final String REPO_RENAME = "repo.rename";
  public static final String REPO_UPDATE = "repo.update";
  public static final String REPO_SETTINGS_UPDATE = "repo.settings-update";
  public static final String REPO_DELETE = "repo.delete";

  public static final String KEY_STORE_CREATE = "key-store.create";
  public static final String KEY_STORE_DELETE = "key-store.delete";
  public static final String KEY_STORE_PUBLIC_KEY_ADD = "key-store.public-key-add";
  public static final String KEY_STORE_PUBLIC_KEY_DELETE = "key-store.public-key-delete";

  /** The upstreams of a proxy repository (RPS-2977); the target is the URL of the upstream. */
  public static final String PROXY_CREATE = "proxy.create";

  public static final String PROXY_UPDATE = "proxy.update";
  public static final String PROXY_REORDER = "proxy.reorder";
  public static final String PROXY_DELETE = "proxy.delete";
  public static final String PROXY_CACHE_CLEAR = "proxy-cache.clear";

  public static final String RETENTION_POLICY_UPDATE = "retention-policy.update";
  public static final String RETENTION_POLICY_ENABLE = "retention-policy.enable";
  public static final String RETENTION_POLICY_DISABLE = "retention-policy.disable";
  public static final String RETENTION_POLICY_RUN = "retention-policy.run";

  public static final String CLEANUP_POLICY_UPDATE = "cleanup-policy.update";
  public static final String CLEANUP_POLICY_ENABLE = "cleanup-policy.enable";
  public static final String CLEANUP_POLICY_DISABLE = "cleanup-policy.disable";
  public static final String CLEANUP_POLICY_RUN = "cleanup-policy.run";

  public static final String SCAN_TRIGGER = "scan.trigger";

  // RPS-2877: the teams of the instance (Repsy Cloud records them as org.team.*).
  public static final String TEAM_CREATE = "team.create";
  public static final String TEAM_UPDATE = "team.update";
  public static final String TEAM_DELETE = "team.delete";
  public static final String TEAM_MEMBER_ADD = "team.member-add";
  public static final String TEAM_MEMBER_REMOVE = "team.member-remove";

  /** A team was granted a permission on a repo, or its permission changed. */
  public static final String TEAM_REPO_GRANT = "team.repo-grant";

  public static final String TEAM_REPO_REVOKE = "team.repo-revoke";

  /** A team's permission on every repository set or changed (RPS-2916). */
  public static final String TEAM_ALL_REPOS_GRANT = "team.all-repos-grant";

  /** A team's permission on every repository taken away (RPS-2916). */
  public static final String TEAM_ALL_REPOS_REVOKE = "team.all-repos-revoke";

  // RPS-2930: the SSO connection of the instance (the same codes as Repsy Cloud's).
  public static final String SSO_CONNECTION_CREATE = "sso.connection.create";
  public static final String SSO_CONNECTION_UPDATE = "sso.connection.update";
  public static final String SSO_CONNECTION_DELETE = "sso.connection.delete";

  /** An SSO identity linked to an existing user after its password sign-in (RPS-2931). */
  public static final String SSO_IDENTITY_LINK = "sso.identity.link";

  // RPS-2934: an access rule of the SSO connection created, changed or deleted.
  public static final String SSO_ACCESS_RULE_CREATE = "sso.access-rule.create";
  public static final String SSO_ACCESS_RULE_UPDATE = "sso.access-rule.update";
  public static final String SSO_ACCESS_RULE_DELETE = "sso.access-rule.delete";

  // RPS-2933: require SSO, the SSO_DISABLED switch and the users SSO manages (Cloud's codes).
  /** {@code require_sso} of the connection switched on or off. */
  public static final String SSO_ENFORCEMENT_CHANGE = "sso.enforcement.change";

  /** The connection switched off by the system: {@code SSO_DISABLED=true} at startup. */
  public static final String SSO_CONNECTION_DISABLE = "sso.connection.disable";

  /**
   * The master key of the storage encryption set up (RPS-2951): generated in the panel, or found in
   * {@code STORAGE_ENCRYPT_KEY} at the first start (actor {@code system}). Details: the key id is
   * the target, {@code method} is {@code panel} or {@code environment}; never the key.
   */
  public static final String STORAGE_KEY_CREATE = "storage-key.create";

  /** The recovery file of the storage master key downloaded (RPS-2951). */
  public static final String STORAGE_KEY_RECOVERY_EXPORT = "storage-key.recovery-export";

  /** The recovery file of a master key generated in the panel confirmed (RPS-2951). */
  public static final String STORAGE_KEY_RECOVERY_CONFIRM = "storage-key.recovery-confirm";

  /**
   * A rotation of the storage master key started in the panel (RPS-2952): the new key is generated
   * and waits for its recovery file. The target is the new key id.
   */
  public static final String STORAGE_KEY_ROTATION_START = "storage-key.rotation-start";

  /** A rotation started in the panel cancelled; its new key is discarded (RPS-2952). */
  public static final String STORAGE_KEY_ROTATION_CANCEL = "storage-key.rotation-cancel";

  /**
   * The storage master key rotated (RPS-2952): every repository key rewrapped under the new key,
   * the old one retired, no object rewritten. The target is the new key id; details: {@code from}
   * and {@code to} key ids, {@code count} of keys rewrapped, {@code method} {@code panel} or {@code
   * environment} (actor {@code system}, {@code STORAGE_ENCRYPT_KEY_PREVIOUS} at startup).
   */
  public static final String STORAGE_KEY_ROTATE = "storage-key.rotate";

  /**
   * A rekey of a repository started (RPS-2952): a new repository key, the objects moved to it in
   * the background. Details: {@code from} and {@code to} repository key ids.
   */
  public static final String STORAGE_KEY_REKEY_START = "storage-key.rekey-start";

  /**
   * A rekey of a repository finished and its previous key deleted (RPS-2952, actor {@code system}).
   * Details: {@code count} of objects moved.
   */
  public static final String STORAGE_KEY_REKEY_FINISH = "storage-key.rekey-finish";

  /**
   * The keys of a deleted repository deleted once its trash window ended: what is left of its
   * objects can no longer be decrypted (RPS-2952, crypto-shredding, actor {@code system}). The
   * target is the repository id; details: {@code count} of keys.
   */
  public static final String STORAGE_KEY_SHRED = "storage-key.shred";

  /**
   * A database backup started by an ADMIN in the panel (RPS-2971). The target is the database
   * dialect; the backup itself is recorded by {@link #DATABASE_BACKUP_CREATE} when it is stored.
   */
  public static final String DATABASE_BACKUP_START = "database-backup.start";

  /**
   * A database backup encrypted and stored, or a failed one (outcome {@code FAILED}, details:
   * {@code reason}), scheduled or started in the panel (RPS-2971, actor {@code system}). The target
   * is the name of the backup object.
   */
  public static final String DATABASE_BACKUP_CREATE = "database-backup.create";

  /**
   * A database backup restored into the empty database of this start (RPS-2971, {@code
   * REPSY_BACKUP_RESTORE}, actor {@code system}). The target is the name of the backup object.
   */
  public static final String DATABASE_BACKUP_RESTORE = "database-backup.restore";

  /**
   * A run of the migration to encrypted storage started or taken up again (RPS-2970). The target is
   * the run id; details: {@code to}, the target backend, and {@code method} {@code full} or {@code
   * sync}.
   */
  public static final String STORAGE_MIGRATION_START = "storage-migration.start";

  /** A running migration to encrypted storage stopped by an ADMIN (RPS-2970). */
  public static final String STORAGE_MIGRATION_STOP = "storage-migration.stop";

  /**
   * A run of the migration to encrypted storage ended (RPS-2970, actor {@code system}). Details:
   * {@code status} {@code COMPLETED} or {@code FAILED}, {@code count} of objects copied.
   */
  public static final String STORAGE_MIGRATION_FINISH = "storage-migration.finish";

  /** A user the connection manages suspended: sessions ended, tokens revoked. */
  public static final String SSO_MEMBER_SUSPEND = "sso.member.suspend";

  /** A suspended user let in again. */
  public static final String SSO_MEMBER_REACTIVATE = "sso.member.reactivate";

  /** A user the connection managed turned back into a local one. */
  public static final String SSO_MEMBER_RELEASE = "sso.member.release";

  /** The refused credentials of one client on one repo's protocol routes, in one window. */
  public static final String AUTH_PROTOCOL_LOGIN = "auth.protocol-login";

  /** A scheduled retention run ended; the deleted versions are in its run history. */
  public static final String RETENTION_RUN_FINISH = "retention-run.finish";

  /** A scheduled Docker cleanup run ended; the deleted tags are in its run history. */
  public static final String CLEANUP_RUN_FINISH = "cleanup-run.finish";

  /** The untagged manifests or orphan layers of a Docker repo were deleted from the panel. */
  public static final String DOCKER_UNUSED_DELETE = "docker.unused-delete";

  // The protocol modules emit these (see ProtocolAuditActions); named here so the list is whole.
  public static final String PACKAGE_VERSION_PUBLISH = ProtocolAuditActions.PACKAGE_VERSION_PUBLISH;
  public static final String PACKAGE_VERSION_DELETE = ProtocolAuditActions.PACKAGE_VERSION_DELETE;
  public static final String PACKAGE_DELETE = ProtocolAuditActions.PACKAGE_DELETE;
  public static final String PACKAGE_VERSION_YANK = ProtocolAuditActions.PACKAGE_VERSION_YANK;
  public static final String PACKAGE_VERSION_UNYANK = ProtocolAuditActions.PACKAGE_VERSION_UNYANK;
  public static final String PACKAGE_VERSION_UNLIST = ProtocolAuditActions.PACKAGE_VERSION_UNLIST;
  public static final String PACKAGE_VERSION_RELIST = ProtocolAuditActions.PACKAGE_VERSION_RELIST;
  public static final String PACKAGE_VERSION_DEPRECATE =
      ProtocolAuditActions.PACKAGE_VERSION_DEPRECATE;
  public static final String NPM_DIST_TAG_ADD = ProtocolAuditActions.NPM_DIST_TAG_ADD;
  public static final String NPM_DIST_TAG_REMOVE = ProtocolAuditActions.NPM_DIST_TAG_REMOVE;
  public static final String DOCKER_TAG_PUSH = ProtocolAuditActions.DOCKER_TAG_PUSH;
  public static final String DOCKER_TAG_DELETE = ProtocolAuditActions.DOCKER_TAG_DELETE;

  private AuditActions() {}
}
