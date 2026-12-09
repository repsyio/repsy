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

/** The action in plain words, or its code when this panel does not know it. */
export function auditActionLabel(code: string): string {
  return (AUDIT_ACTION_LABELS as Readonly<Record<string, string>>)[code] ?? code;
}

/** The action codes of the group of this label, or none when no group has it. */
export function auditActionsOfGroup(label: string): AuditAction[] {
  const group = AUDIT_ACTION_GROUPS.find((candidate) => candidate.label === label);

  if (!group) {
    return [];
  }

  return (Object.values(AuditAction) as AuditAction[]).filter((code) =>
    group.prefixes.some((prefix) => code.startsWith(prefix)),
  );
}

/** The start of a date range preset (`24 h`, `7 d`, `30 d`), counted back from `now`; undefined for any other. */
export function auditRangeStart(preset: string, now: Date): Date | undefined {
  const hours: Record<string, number> = { '24 h': 24, '7 d': 24 * 7, '30 d': 24 * 30 };
  const span = hours[preset];

  return span === undefined ? undefined : new Date(now.getTime() - span * 60 * 60 * 1000);
}

/** The value of a `datetime-local` input as an ISO instant, or undefined when it is empty or invalid. */
export function localDateTimeToIso(value: string | null | undefined): string | undefined {
  if (!value) {
    return undefined;
  }

  const date = new Date(value);

  return Number.isNaN(date.getTime()) ? undefined : date.toISOString();
}
