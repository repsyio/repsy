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
 * The version policy of a Maven repo (RPS-2785), with the real `mvn deploy` and `mvn dependency:get`. Under SemVer
 * a new `1.0` is refused with 403 `versionPolicyViolated` and nothing is stored, `1.0.1` is stored and resolves, and
 * a version that existed before the policy was set can be deployed again (only a new version is checked).
 */
import { RepoType, VersionPolicy } from '../../src/api/panel-backend.js';
import { mavenAdapter } from '../../src/clients/maven-adapter.js';
import {
  adminCredential,
  minimalPom,
  rawPut,
  splitPackageName,
  versionDir,
} from '../../src/clients/maven-raw.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import {
  expectPublishRefusedByPolicy,
  expectPublishStored,
  policyWorld,
} from '../../src/scenarios/version-policy.js';
import { setVersionPolicy } from '../../src/seed/version-policy.js';

const SEMVER = { policy: VersionPolicy.SEMVER, allowOverride: true };

test.describe('maven > version policy (RPS-2785)', { tag: '@settings' }, () => {
  test.setTimeout(300_000);

  test('maven > a SemVer policy refuses mvn deploy of 1.0 with 403 versionPolicyViolated and stores 1.0.1', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.MAVEN);
    const packageName = `io.repsy.e2e.${seeder.runId}:vp`;
    await setVersionPolicy(seeder, repo.name, SEMVER);

    await expectPublishRefusedByPolicy(
      mavenAdapter,
      policyWorld('maven', repo.name, packageName, '1.0'),
    );
    const [groupId, artifactId] = splitPackageName(packageName);
    const raw = await rawPut(
      repo.name,
      adminCredential(),
      `${versionDir(groupId, artifactId, '1.0')}/${artifactId}-1.0.pom`,
      minimalPom(groupId, artifactId, '1.0'),
      'application/octet-stream',
    );
    expect(raw.status, 'the POM upload').toBe(403);
    expect(raw.msgId, 'the error code').toBe(ERROR_CODES.VERSION_POLICY_VIOLATED);

    await expectPublishStored(mavenAdapter, policyWorld('maven', repo.name, packageName, '1.0.1'));
  });

  test('maven > a version deployed before the SemVer policy was set can be deployed again', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.MAVEN);
    const world = policyWorld(
      'maven',
      repo.name,
      `io.repsy.e2e.${seeder.runId}:vp-existing`,
      '1.0',
      { redeploy: true },
    );
    await seeder.setSettings(repo.name, { allowOverride: true });
    await mavenAdapter.seedPublish(world);

    await setVersionPolicy(seeder, repo.name, SEMVER);
    await expectPublishStored(mavenAdapter, world);
  });
});
