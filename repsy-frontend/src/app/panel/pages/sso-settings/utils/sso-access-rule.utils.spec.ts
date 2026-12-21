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

import { SsoAccessRuleInfo, SsoAccessRuleRole } from '../../../../../generated/api';
import {
  accessRuleErrorOf,
  accessRuleFormOf,
  ADMIN_TARGET,
  MAX_ACCESS_RULES,
  targetOf,
  teamTargetOf,
} from './sso-access-rule.utils';

const rule = (extra: Partial<SsoAccessRuleInfo>): SsoAccessRuleInfo => ({
  id: 'rule-1',
  createdAt: '2026-12-20T10:00:00Z',
  updatedAt: '2026-12-20T10:00:00Z',
  ...extra,
});

describe('sso-access-rule.utils', () => {
  it('names the target of a stored rule', () => {
    expect(targetOf(rule({ team: 'backend', role: null }))).toBe(teamTargetOf('backend'));
    expect(targetOf(rule({ team: null, role: SsoAccessRuleRole.Admin }))).toBe(ADMIN_TARGET);
  });

  it('sends a team rule with the group trimmed', () => {
    expect(accessRuleFormOf('  engineering ', teamTargetOf('backend'))).toEqual({
      group: 'engineering',
      team: 'backend',
      role: null,
    });
  });

  it('sends an ADMIN rule of every SSO user for a blank group', () => {
    expect(accessRuleFormOf('   ', ADMIN_TARGET)).toEqual({ group: null, team: null, role: SsoAccessRuleRole.Admin });
  });

  it('explains every refusal of a rule, and leaves others to the problem', () => {
    expect(accessRuleErrorOf('ssoAccessRuleExists')).toContain('already exists');
    expect(accessRuleErrorOf('ssoAccessRuleLimitReached')).toContain(String(MAX_ACCESS_RULES));
    expect(accessRuleErrorOf('ssoAccessRuleNotFound')).toContain('no longer exists');
    expect(accessRuleErrorOf('teamNotFound')).toContain('team');
    expect(accessRuleErrorOf('validationError')).toBeNull();
    expect(accessRuleErrorOf(undefined)).toBeNull();
  });
});
