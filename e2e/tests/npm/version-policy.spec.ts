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
 * The version policy of an npm repo (RPS-2785), with the real `npm publish` and `npm install`. npm itself only
 * takes SemVer versions, so the policy under test is CalVer (`YYYY.MM.MICRO`), whose versions are SemVer too: a
 * new `1.0.0` is refused with 403 `versionPolicyViolated` and nothing is stored, `2026.12.1` is stored and
 * installs, and a version that existed before the policy was set can be published again (only a new version is
 * checked).
 */
import { RepoType, VersionPolicy } from '../../src/api/panel-backend.js';
import { npmAdapter } from '../../src/clients/npm.js';
import {
  adminCredential,
  buildPublishDocument,
  buildTarball,
  rawPublish,
} from '../../src/clients/npm-raw.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import {
  expectPublishRefusedByPolicy,
  expectPublishStored,
  policyWorld,
} from '../../src/scenarios/version-policy.js';
import { setVersionPolicy } from '../../src/seed/version-policy.js';

const CALVER = { policy: VersionPolicy.CALVER, pattern: 'YYYY.MM.MICRO', allowOverride: true };

test.describe('npm > version policy (RPS-2785)', { tag: '@settings' }, () => {
  test.setTimeout(240_000);

  test('npm > a CalVer policy refuses npm publish of 1.0.0 with 403 versionPolicyViolated and stores 2026.12.1', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const packageName = `e2e-${seeder.runId}-vp`;
    await setVersionPolicy(seeder, repo.name, CALVER);

    await expectPublishRefusedByPolicy(
      npmAdapter,
      policyWorld('npm', repo.name, packageName, '1.0.0'),
    );
    const raw = await rawPublish(
      repo.name,
      adminCredential(),
      packageName,
      buildPublishDocument({
        repoName: repo.name,
        packageName,
        version: '1.0.0',
        tarballBytes: buildTarball({ packageName, version: '1.0.0' }),
      }),
    );
    expect(raw.status, 'the publish request').toBe(403);
    expect(raw.msgId, 'the error code').toBe(ERROR_CODES.VERSION_POLICY_VIOLATED);

    await expectPublishStored(npmAdapter, policyWorld('npm', repo.name, packageName, '2026.12.1'));
  });

  test('npm > a version published before the CalVer policy was set can be published again', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const packageName = `e2e-${seeder.runId}-vp-existing`;
    const world = policyWorld('npm', repo.name, packageName, '1.0.0', {
      redeploy: true,
    });
    await seeder.setSettings(repo.name, { allowOverride: true });
    await npmAdapter.seedPublish(world);

    await setVersionPolicy(seeder, repo.name, CALVER);
    await expectPublishStored(npmAdapter, world);
  });
});
