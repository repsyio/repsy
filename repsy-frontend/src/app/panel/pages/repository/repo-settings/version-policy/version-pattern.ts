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
 * Checks a version pattern in the browser before it is saved (RPS-2785), so a mistake shows next to the field instead
 * of as a refused save. The backend checks again and has the last word: it runs patterns on RE2, which knows no
 * look-around and no back-reference.
 */

/** The calver.org tokens the backend accepts, longest first, each with what it shows in an example. */
const CALVER_TOKENS: [string, (date: Date) => string][] = [
  ['MODIFIER', () => 'rc.1'],
  ['MAJOR', () => '1'],
  ['MINOR', () => '0'],
  ['MICRO', () => '0'],
  ['YYYY', (date) => String(date.getFullYear())],
  ['YY', (date) => String(date.getFullYear() - 2000)],
  ['0Y', (date) => String(date.getFullYear() - 2000).padStart(2, '0')],
  ['MM', (date) => String(date.getMonth() + 1)],
  ['0M', (date) => String(date.getMonth() + 1).padStart(2, '0')],
  ['WW', (date) => String(isoWeek(date))],
  ['0W', (date) => String(isoWeek(date)).padStart(2, '0')],
  ['DD', (date) => String(date.getDate())],
  ['0D', (date) => String(date.getDate()).padStart(2, '0')],
];

const CALVER_SEPARATORS = '.-_+';

/** What RE2 refuses although a browser accepts it: look-ahead, look-behind and back-references. */
const RE2_UNSUPPORTED = /\(\?[=!]|\(\?<[=!]|\\[1-9]/;

export const MAX_PATTERN_LENGTH = 255;

export interface PatternCheck {
  /** Why the pattern cannot be saved, or null when it can. */
  error: string | null;
  /** A version the pattern accepts, shown under a CalVer format; null for a regex. */
  example: string | null;
}

/** Checks a CalVer format and builds an example of it from `today`. */
export function checkCalVer(format: string, today = new Date()): PatternCheck {
  let example = '';
  let tokens = 0;
  let index = 0;

  while (index < format.length) {
    const token = CALVER_TOKENS.find(([name]) => format.startsWith(name, index));

    if (token) {
      example += token[1](today);
      index += token[0].length;
      tokens++;
    } else if (CALVER_SEPARATORS.includes(format[index])) {
      example += format[index];
      index++;
    } else {
      return { error: `"${format.slice(index)}" is not a CalVer token or separator`, example: null };
    }
  }

  return tokens === 0 ? { error: 'Use at least one token, such as YYYY', example: null } : { error: null, example };
}

/** Checks a regular expression as far as a browser can tell what RE2 accepts. */
export function checkRegex(pattern: string): PatternCheck {
  if (RE2_UNSUPPORTED.test(pattern)) {
    return { error: 'Look-arounds and back-references are not supported', example: null };
  }

  try {
    new RegExp(pattern);
  } catch {
    return { error: 'Not a valid regular expression', example: null };
  }

  return { error: null, example: null };
}

export function checkPattern(kind: 'CALVER' | 'REGEX', pattern: string): PatternCheck {
  if (pattern.length > MAX_PATTERN_LENGTH) {
    return { error: `At most ${MAX_PATTERN_LENGTH} characters`, example: null };
  }

  return kind === 'CALVER' ? checkCalVer(pattern) : checkRegex(pattern);
}

/** A Docker tag, the OCI distribution grammar the backend checks exempt tags against. */
export function isDockerTag(tag: string): boolean {
  return /^\w[\w.-]{0,127}$/.test(tag);
}

function isoWeek(date: Date): number {
  const day = new Date(Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()));
  const weekday = day.getUTCDay() || 7;
  day.setUTCDate(day.getUTCDate() + 4 - weekday);
  const yearStart = new Date(Date.UTC(day.getUTCFullYear(), 0, 1));

  return Math.ceil(((day.getTime() - yearStart.getTime()) / 86400000 + 1) / 7);
}
