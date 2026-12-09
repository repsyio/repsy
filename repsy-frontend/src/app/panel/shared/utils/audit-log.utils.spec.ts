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

import { AuditAction } from '../../../../generated/api';
import { AUDIT_ACTION_GROUPS, AUDIT_ACTION_LABELS } from '../../../shared/constants/audit-actions';
import { auditActionLabel, auditActionsOfGroup, auditRangeStart, localDateTimeToIso } from './audit-log.utils';

describe('audit log utils', () => {
  it('names a known action in words and falls back to the code for an unknown one', () => {
    expect(auditActionLabel('repo.create')).toBe('Created repository');
    expect(auditActionLabel('future.action')).toBe('future.action');
  });

  it('has a label for every action of the spec', () => {
    for (const code of Object.values(AuditAction)) {
      expect(AUDIT_ACTION_LABELS[code]).withContext(code).toBeTruthy();
    }
  });

  it('puts every action of the spec in exactly one group', () => {
    for (const code of Object.values(AuditAction)) {
      const groups = AUDIT_ACTION_GROUPS.filter((group) => auditActionsOfGroup(group.label).includes(code));
      expect(groups.length).withContext(code).toBe(1);
    }
  });

  it('lists the codes of a group, and none for an unknown label', () => {
    expect(auditActionsOfGroup('Sign-ins')).toEqual([
      'auth.login',
      'auth.logout',
      'auth.token-refresh',
      'auth.protocol-login',
    ]);
    expect(auditActionsOfGroup('All actions')).toEqual([]);
  });

  it('counts a preset back from now and leaves the custom range open', () => {
    const now = new Date('2026-12-09T12:00:00Z');

    expect(auditRangeStart('24 h', now)?.toISOString()).toBe('2026-12-08T12:00:00.000Z');
    expect(auditRangeStart('7 d', now)?.toISOString()).toBe('2026-12-02T12:00:00.000Z');
    expect(auditRangeStart('30 d', now)?.toISOString()).toBe('2026-11-09T12:00:00.000Z');
    expect(auditRangeStart('Custom', now)).toBeUndefined();
  });

  it('turns a datetime-local value into an instant and ignores an empty or invalid one', () => {
    expect(localDateTimeToIso('2026-12-01T10:00')).toBe(new Date('2026-12-01T10:00').toISOString());
    expect(localDateTimeToIso('')).toBeUndefined();
    expect(localDateTimeToIso('not a date')).toBeUndefined();
  });
});
