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

import { SsoAccessRuleForm, SsoAccessRuleInfo, SsoAccessRuleRole } from '../../../../../generated/api';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';

/** The most access rules a connection holds (`ssoAccessRuleLimitReached` past it). */
export const MAX_ACCESS_RULES = 100;

/** The value of the target select: the ADMIN role, or a team by its slug. */
export const ADMIN_TARGET = 'role:ADMIN';
const TEAM_PREFIX = 'team:';

export function teamTargetOf(slug: string): string {
  return TEAM_PREFIX + slug;
}

/** The select value of a stored rule. */
export function targetOf(rule: SsoAccessRuleInfo): string {
  return rule.team ? teamTargetOf(rule.team) : ADMIN_TARGET;
}

/** The request body of a group (blank for every SSO user) and a select value. */
export function accessRuleFormOf(group: string, target: string): SsoAccessRuleForm {
  const trimmed = group.trim() || null;
  if (target.startsWith(TEAM_PREFIX)) {
    return { group: trimmed, team: target.slice(TEAM_PREFIX.length), role: null };
  }
  return { group: trimmed, team: null, role: SsoAccessRuleRole.Admin };
}

/** The message of a refused create or change, or null for the problem's own detail. */
export function accessRuleErrorOf(code: string | undefined): string | null {
  switch (code) {
    case ERROR_CODES.SSO_ACCESS_RULE_EXISTS:
      return 'A rule with this group and target already exists';
    case ERROR_CODES.SSO_ACCESS_RULE_LIMIT_REACHED:
      return `The connection has at most ${MAX_ACCESS_RULES} access rules`;
    case ERROR_CODES.SSO_ACCESS_RULE_NOT_FOUND:
      return 'The rule no longer exists: another ADMIN removed it';
    case ERROR_CODES.TEAM_NOT_FOUND:
      return 'The team no longer exists';
    default:
      return null;
  }
}
