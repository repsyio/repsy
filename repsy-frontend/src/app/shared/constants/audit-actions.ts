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

import { AuditAction } from '../../../generated/api';

/**
 * Every audit action in plain words (RPS-2849), keyed by its code. Typed on the spec's `AuditAction`, so a code the
 * backend adds fails the build until it has a label here; an older code the spec dropped falls back to the code itself
 * (`auditActionLabel`).
 */
export const AUDIT_ACTION_LABELS: Readonly<Record<AuditAction, string>> = {
  'auth.login': 'Signed in',
  'auth.logout': 'Signed out',
  'auth.token-refresh': 'Refreshed session',
  'auth.protocol-login': 'Refused protocol sign-in',
  'user.create': 'Created user',
  'user.update': 'Updated user',
  'user.delete': 'Deleted user',
  'user.password-reset': 'Reset password',
  'user.password-change': 'Changed password',
  'user.username-change': 'Changed username',
  'access-token.create': 'Created access token',
  'access-token.rotate': 'Rotated access token',
  'access-token.revoke': 'Revoked access token',
  'connector.authorize': 'Connected application',
  'connector.revoke': 'Disconnected application',
  'deploy-token.create': 'Created deploy token',
  'deploy-token.rotate': 'Rotated deploy token',
  'deploy-token.revoke': 'Revoked deploy token',
  'repo.create': 'Created repository',
  'repo.rename': 'Renamed repository',
  'repo.update': 'Updated repository',
  'repo.settings-update': 'Changed repository settings',
  'repo.delete': 'Deleted repository',
  'key-store.create': 'Created key store',
  'key-store.delete': 'Deleted key store',
  'key-store.public-key-add': 'Added public key',
  'key-store.public-key-delete': 'Removed public key',
  'proxy.create': 'Added proxy',
  'proxy.update': 'Changed proxy',
  'proxy.reorder': 'Changed proxy order',
  'proxy.delete': 'Deleted proxy',
  'proxy-cache.clear': 'Cleared proxy cache',
  'retention-policy.update': 'Changed retention policy',
  'retention-policy.enable': 'Enabled retention policy',
  'retention-policy.disable': 'Disabled retention policy',
  'retention-policy.run': 'Started retention run',
  'retention-run.finish': 'Retention run finished',
  'cleanup-policy.update': 'Changed cleanup policy',
  'cleanup-policy.enable': 'Enabled cleanup policy',
  'cleanup-policy.disable': 'Disabled cleanup policy',
  'cleanup-policy.run': 'Started cleanup run',
  'cleanup-run.finish': 'Cleanup run finished',
  'scan.trigger': 'Started scan',
  'package.version.publish': 'Published version',
  'package.version.delete': 'Deleted version',
  'package.delete': 'Deleted package',
  'package.version.yank': 'Yanked version',
  'package.version.unyank': 'Restored yanked version',
  'package.version.unlist': 'Unlisted version',
  'package.version.relist': 'Relisted version',
  'package.version.deprecate': 'Deprecated version',
  'npm.dist-tag.add': 'Added dist-tag',
  'npm.dist-tag.remove': 'Removed dist-tag',
  'docker.tag.push': 'Pushed tag',
  'docker.tag.delete': 'Deleted tag',
  'docker.unused-delete': 'Deleted unused manifests and layers',
  'team.create': 'Created team',
  'team.update': 'Updated team',
  'team.delete': 'Deleted team',
  'team.member-add': 'Added team member',
  'team.member-remove': 'Removed team member',
  'team.repo-grant': 'Granted team repository access',
  'team.repo-revoke': 'Revoked team repository access',
  'team.all-repos-grant': 'Granted team access to all repositories',
  'team.all-repos-revoke': 'Revoked team access to all repositories',
  'sso.connection.create': 'Set up single sign-on',
  'sso.connection.update': 'Changed single sign-on',
  'sso.connection.delete': 'Removed single sign-on',
  'sso.identity.link': 'Linked a single sign-on identity',
  'sso.access-rule.create': 'Created a single sign-on access rule',
  'sso.access-rule.update': 'Changed a single sign-on access rule',
  'sso.access-rule.delete': 'Deleted a single sign-on access rule',
  'sso.enforcement.change': 'Changed whether single sign-on is required',
  'sso.connection.disable': 'Turned single sign-on off',
  'sso.member.suspend': 'Suspended a single sign-on user',
  'sso.member.reactivate': 'Reactivated a single sign-on user',
  'sso.member.release': 'Released a user from single sign-on',
  'storage-key.create': 'Set up the storage master key',
  'storage-key.recovery-export': 'Downloaded the storage recovery file',
  'storage-key.recovery-confirm': 'Confirmed the storage recovery file',
  'storage-key.rotation-start': 'Started a rotation of the storage master key',
  'storage-key.rotation-cancel': 'Cancelled a rotation of the storage master key',
  'storage-key.rotate': 'Rotated the storage master key',
  'storage-key.rekey-start': 'Started the rekey of a repository',
  'storage-key.rekey-finish': 'Finished the rekey of a repository',
  'storage-key.shred': 'Shredded the storage keys of a deleted repository',
  'database-backup.start': 'Started a database backup',
  'database-backup.create': 'Stored an encrypted database backup',
  'database-backup.restore': 'Restored a database backup',
  'storage-migration.start': 'Started the migration to encrypted storage',
  'storage-migration.stop': 'Stopped the migration to encrypted storage',
  'storage-migration.finish': 'Finished a run of the migration to encrypted storage',
};

/** A filter choice of the audit log: a group of actions by what they act on. */
export interface AuditActionGroup {
  label: string;
  /** The code prefixes of the group's actions. */
  prefixes: readonly string[];
}

/** The action groups of the audit log filter, in the order the selector lists them. */
export const AUDIT_ACTION_GROUPS: readonly AuditActionGroup[] = [
  { label: 'Sign-ins', prefixes: ['auth.'] },
  { label: 'Users', prefixes: ['user.'] },
  { label: 'Teams', prefixes: ['team.'] },
  { label: 'Single sign-on', prefixes: ['sso.'] },
  { label: 'Storage encryption', prefixes: ['storage-key.', 'storage-migration.', 'database-backup.'] },
  { label: 'Tokens and applications', prefixes: ['access-token.', 'deploy-token.', 'connector.'] },
  { label: 'Repositories', prefixes: ['repo.', 'key-store.', 'proxy.', 'proxy-cache.'] },
  { label: 'Policies and runs', prefixes: ['retention-', 'cleanup-'] },
  { label: 'Packages', prefixes: ['package.', 'npm.', 'docker.', 'scan.'] },
];

/** The remixicon of each actor type in the audit log. */
export const AUDIT_ACTOR_ICONS: Readonly<Record<string, string>> = {
  USER: 'ri-user-line',
  ACCESS_TOKEN: 'ri-key-2-line',
  DEPLOY_TOKEN: 'ri-key-line',
  SYSTEM: 'ri-time-line',
  ANONYMOUS: 'ri-question-line',
};

/** The words of each actor type, shown next to a token's name. */
export const AUDIT_ACTOR_TYPE_LABELS: Readonly<Record<string, string>> = {
  USER: 'user',
  ACCESS_TOKEN: 'access token',
  DEPLOY_TOKEN: 'deploy token',
  SYSTEM: 'scheduled task',
  ANONYMOUS: 'not signed in',
};

/** The date range presets of the audit log; `7 d` is the default. */
export const AUDIT_RANGE_PRESETS: readonly string[] = ['24 h', '7 d', '30 d', 'Custom'];

export const AUDIT_DEFAULT_RANGE = '7 d';

export const AUDIT_CUSTOM_RANGE = 'Custom';

export const AUDIT_ALL_ACTIONS = 'All actions';

export const AUDIT_ALL_OUTCOMES = 'All outcomes';

/** The outcome filter choices, by their label. */
export const AUDIT_OUTCOME_LABELS: Readonly<Record<string, string>> = {
  SUCCESS: 'Success',
  DENIED: 'Denied',
  FAILED: 'Failed',
};

export const AUDIT_PAGE_SIZES: readonly number[] = [10, 25, 50];
