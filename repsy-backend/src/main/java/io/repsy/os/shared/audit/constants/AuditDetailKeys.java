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
import java.util.Set;

/**
 * The only keys an audit event's {@code details} may hold (RPS-2846). It is an allow-list so that a
 * secret (a password, a token value, an OTP, a private key) cannot reach the log by accident: a key
 * that is not here is a programming error and is refused. {@code AuditDetailKeysTest} keeps
 * secret-like names out of it.
 */
public final class AuditDetailKeys {

  /** The value before the change, for a rename or a single-field change. */
  public static final String FROM = "from";

  /** The value after the change. */
  public static final String TO = "to";

  /** The changed fields of a settings update: field name to {@code {from, to}}. */
  public static final String CHANGES = "changes";

  public static final String ROLE = "role";
  public static final String PREVIOUS_ROLE = "previousRole";
  public static final String REPO_TYPE = "repoType";
  public static final String PRIVATE_REPO = "privateRepo";
  public static final String TOKEN_KIND = "tokenKind";
  public static final String SCOPES = "scopes";
  public static final String PERMISSION = "permission";
  public static final String EXPIRES_AT = "expiresAt";
  public static final String CLIENT_NAME = "clientName";
  public static final String REASON = "reason";
  public static final String FINGERPRINT = "fingerprint";
  public static final String PACKAGE_NAME = ProtocolAuditActions.DETAIL_PACKAGE_NAME;
  public static final String VERSION = ProtocolAuditActions.DETAIL_VERSION;
  public static final String TAG = ProtocolAuditActions.DETAIL_TAG;

  /** How many times it happened in the event's window (an aggregated failure). */
  public static final String COUNT = "count";

  /** The first and the last time of an aggregated event. */
  public static final String FIRST_AT = "firstAt";

  public static final String LAST_AT = "lastAt";
  public static final String STATUS = "status";
  public static final String MANUAL = "manual";
  public static final String DELETED_VERSIONS = "deletedVersions";
  public static final String FAILED_VERSIONS = "failedVersions";
  public static final String FREED_BYTES = "freedBytes";
  public static final String DELETED_MANIFESTS = "deletedManifests";
  public static final String ORPHAN_LAYERS = "orphanLayers";
  public static final String IMAGE = "image";

  /** The username of a team member (RPS-2877). */
  public static final String MEMBER = "member";

  /** The permission a team had on a repo before a grant changed or revoked it (RPS-2877). */
  public static final String PREVIOUS_PERMISSION = "previousPermission";

  /** The protocol of an SSO connection, {@code oidc} or {@code saml} (RPS-2930). */
  public static final String METHOD = "method";

  /**
   * The id of the SSO access rule that made a change at a sign-in, or of the rule an event names
   * (RPS-2934); empty when the rule that made a membership was deleted.
   */
  public static final String RULE = "rule";

  /** The IdP group of an SSO access rule; empty for every SSO user (RPS-2934). */
  public static final String GROUP = "group";

  /** The slug of the team of an SSO access rule (RPS-2934). */
  public static final String TEAM = "team";

  /** Every allowed key. */
  public static final Set<String> ALL =
      Set.of(
          FROM,
          TO,
          CHANGES,
          ROLE,
          PREVIOUS_ROLE,
          REPO_TYPE,
          PRIVATE_REPO,
          TOKEN_KIND,
          SCOPES,
          PERMISSION,
          EXPIRES_AT,
          CLIENT_NAME,
          REASON,
          FINGERPRINT,
          PACKAGE_NAME,
          VERSION,
          TAG,
          COUNT,
          FIRST_AT,
          LAST_AT,
          STATUS,
          MANUAL,
          DELETED_VERSIONS,
          FAILED_VERSIONS,
          FREED_BYTES,
          DELETED_MANIFESTS,
          ORPHAN_LAYERS,
          IMAGE,
          MEMBER,
          PREVIOUS_PERMISSION,
          METHOD,
          RULE,
          GROUP,
          TEAM);

  private AuditDetailKeys() {}
}
