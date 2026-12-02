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
 * The version policy of a repository (RPS-2785) as the specs set it: `versionPolicy`, the CalVer format or regular
 * expression `versionPattern`, and Docker's `versionPolicyExemptTags` (one string, comma or blank separated; an empty
 * string clears the list). The settings live on the repo row, so deleting the repo (the seeder's cleanup) removes
 * them.
 */
import type { RepoSettingsForm, VersionPolicy } from '../api/panel-backend.js';
import type { Seeder } from './seeder.js';

export interface VersionPolicySettings {
  policy: VersionPolicy;
  pattern?: string;
  exemptTags?: string;
  allowOverride?: boolean;
}

/** The `PUT .../settings` body of `settings`. */
export function versionPolicyForm(settings: VersionPolicySettings): RepoSettingsForm {
  return {
    versionPolicy: settings.policy,
    ...(settings.pattern === undefined ? {} : { versionPattern: settings.pattern }),
    ...(settings.exemptTags === undefined ? {} : { versionPolicyExemptTags: settings.exemptTags }),
    ...(settings.allowOverride === undefined ? {} : { allowOverride: settings.allowOverride }),
  } as RepoSettingsForm;
}

export async function setVersionPolicy(
  seeder: Seeder,
  repoName: string,
  settings: VersionPolicySettings,
): Promise<void> {
  await seeder.setSettings(repoName, versionPolicyForm(settings));
}
