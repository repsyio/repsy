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

import { checkCalVer, checkPattern, checkRegex, isDockerTag } from './version-pattern';

// RPS-2785: what the browser can tell about a pattern before it is saved.
describe('version-pattern', () => {
  const today = new Date(2026, 11, 2);

  it('builds an example of a CalVer format from today', () => {
    expect(checkCalVer('YYYY.0M.MICRO', today)).toEqual({ error: null, example: '2026.12.0' });
    expect(checkCalVer('YY.MM.0D-MODIFIER', today)).toEqual({ error: null, example: '26.12.02-rc.1' });
  });

  it('names the part of a CalVer format that is not a token or separator', () => {
    expect(checkCalVer('YYYY/0M', today).error).toBe('"/0M" is not a CalVer token or separator');
    expect(checkCalVer('htrhfervger54tr', today).error).toContain('is not a CalVer token');
  });

  it('wants at least one CalVer token', () => {
    expect(checkCalVer('.-', today).error).toBe('Use at least one token, such as YYYY');
  });

  it('accepts a regular expression a browser and RE2 both understand', () => {
    expect(checkRegex('[0-9]+\\.[0-9]+')).toEqual({ error: null, example: null });
  });

  it('refuses a broken regular expression and what RE2 does not support', () => {
    expect(checkRegex('(').error).toBe('Not a valid regular expression');
    expect(checkRegex('1\\.(?=0)').error).toBe('Look-arounds and back-references are not supported');
    expect(checkRegex('(a)\\1').error).toBe('Look-arounds and back-references are not supported');
  });

  it('refuses a pattern longer than the column', () => {
    expect(checkPattern('REGEX', 'a'.repeat(256)).error).toBe('At most 255 characters');
  });

  it('knows a Docker tag', () => {
    expect(isDockerTag('latest')).toBeTrue();
    expect(isDockerTag('v1.2_rc-1')).toBeTrue();
    expect(isDockerTag('-bad')).toBeFalse();
    expect(isDockerTag('a,b')).toBeFalse();
  });
});
