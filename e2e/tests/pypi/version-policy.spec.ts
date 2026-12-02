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
 * The version policy of a PyPI repo (RPS-2785), with the real `twine upload` and `pip download`. `1.0` is a valid
 * PEP 440 version but not SemVer: under SemVer a new `1.0` is refused with 403 `versionPolicyViolated` and nothing
 * is stored, `1.0.1` is stored and downloads, and a version that existed before the policy was set can be uploaded
 * again (only a new version is checked).
 */
import { RepoType, VersionPolicy } from '../../src/api/panel-backend.js';
import { pypiAdapter } from '../../src/clients/pypi.js';
import { adminCredential, buildWheel, rawUpload } from '../../src/clients/pypi-raw.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import {
  expectPublishRefusedByPolicy,
  expectPublishStored,
  policyWorld,
} from '../../src/scenarios/version-policy.js';
import { setVersionPolicy } from '../../src/seed/version-policy.js';

const SEMVER = { policy: VersionPolicy.SEMVER, allowOverride: true };

test.describe('pypi > version policy (RPS-2785)', { tag: '@settings' }, () => {
  test.setTimeout(240_000);

  test('pypi > a SemVer policy refuses twine upload of 1.0 with 403 versionPolicyViolated and stores 1.0.1', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.PYPI);
    const packageName = `e2e-${seeder.runId}-vp`;
    await setVersionPolicy(seeder, repo.name, SEMVER);

    await expectPublishRefusedByPolicy(
      pypiAdapter,
      policyWorld('pypi', repo.name, packageName, '1.0'),
    );
    const raw = await rawUpload(
      repo.name,
      adminCredential(),
      buildWheel({ name: packageName, version: '1.0', marker: 'vp raw' }),
    );
    expect(raw.status, 'the upload').toBe(403);
    expect(raw.msgId, 'the error code').toBe(ERROR_CODES.VERSION_POLICY_VIOLATED);

    await expectPublishStored(pypiAdapter, policyWorld('pypi', repo.name, packageName, '1.0.1'));
  });

  test('pypi > a version uploaded before the SemVer policy was set can be uploaded again', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.PYPI);
    const world = policyWorld('pypi', repo.name, `e2e-${seeder.runId}-vp-existing`, '1.0', {
      redeploy: true,
    });
    await seeder.setSettings(repo.name, { allowOverride: true });
    await pypiAdapter.seedPublish(world);

    await setVersionPolicy(seeder, repo.name, SEMVER);
    await expectPublishStored(pypiAdapter, world);
  });
});
