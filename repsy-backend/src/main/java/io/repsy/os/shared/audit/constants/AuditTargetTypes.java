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

/** What an audit event acted on ({@code audit_event.target_type}). A client contract too. */
public final class AuditTargetTypes {

  public static final String SESSION = "session";
  public static final String USER = "user";
  public static final String ACCESS_TOKEN = "access-token";
  public static final String DEPLOY_TOKEN = "deploy-token";
  public static final String REPO = "repo";
  public static final String KEY_STORE = "key-store";
  public static final String PUBLIC_KEY = "public-key";
  public static final String PROXY = "proxy";
  public static final String RETENTION_POLICY = "retention-policy";
  public static final String CLEANUP_POLICY = "cleanup-policy";
  public static final String TEAM = "team";
  public static final String SSO_CONNECTION = "sso-connection";
  public static final String STORAGE_MASTER_KEY = "storage-master-key";

  /** The keys of a repository by its id, which outlive the repository until shredded (RPS-2952). */
  public static final String STORAGE_REPO_KEY = "storage-repo-key";

  /** A database backup, by its object name, or the database dialect for a start (RPS-2971). */
  public static final String DATABASE_BACKUP = "database-backup";

  /** A run of the migration to encrypted storage, by its id (RPS-2970). */
  public static final String STORAGE_MIGRATION = "storage-migration";

  public static final String PACKAGE_VERSION = ProtocolAuditActions.TARGET_PACKAGE_VERSION;
  public static final String PACKAGE = ProtocolAuditActions.TARGET_PACKAGE;

  private AuditTargetTypes() {}
}
