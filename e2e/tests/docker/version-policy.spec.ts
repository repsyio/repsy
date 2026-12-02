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
 * The version policy of a Docker repo (RPS-2785), with the real `crane push`. The tag of a manifest push is the
 * version: a tag the policy refuses is answered 403 (OCI `DENIED`, `versionPolicyViolated`) and nothing is stored
 * under it. A tag on the repo's exempt list (`latest`), a push by digest (no tag) and a push to a tag that exists
 * already are never checked. The settings themselves are validated on `PUT .../settings`: a pattern for a policy
 * that takes none, no pattern for one that needs it, and exempt tags that are not Docker tags or not on a Docker
 * repo are 400.
 */
import path from 'node:path';

import { callOperation, expectFailure } from '../../src/api/contract-checks.js';
import { RepoType, VersionPolicy } from '../../src/api/panel-backend.js';
import { craneEnv, renderDockerConfig } from '../../src/clients/docker.js';
import { byDigest, newDockerRepo } from '../../src/clients/docker-client-tests.js';
import { buildImage, type BuiltImage } from '../../src/clients/docker-image.js';
import {
  adminCredential,
  imageRef,
  ociErrorOf,
  rawGetManifest,
  rawPutManifest,
  rawTagsList,
} from '../../src/clients/docker-raw.js';
import { isolatedWorkDir, run, type RunResult } from '../../src/clients/exec.js';
import { env } from '../../src/env.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import { setVersionPolicy } from '../../src/seed/version-policy.js';

/** crane's own plain-HTTP switch (`docker.ts`): needed only for a remote plain-HTTP host. */
const CRANE_INSECURE = env.insecureRegistry ? ['--insecure'] : [];

interface CraneSession {
  work: string;
  crane(args: string[], label: string): Promise<RunResult>;
}

async function openCrane(label: string): Promise<CraneSession> {
  const { home, work } = await isolatedWorkDir(label);
  const admin = adminCredential();
  await renderDockerConfig(home, admin);
  return {
    work,
    crane: (args, runLabel) =>
      run('crane', [...args, ...CRANE_INSECURE], {
        cwd: work,
        env: craneEnv(home),
        timeoutMs: 120_000,
        redact: admin.password ? [admin.password] : [],
        label: runLabel,
      }),
  };
}

/** Builds a fresh image and runs the real `crane push` of it to `ref`. */
async function push(
  session: CraneSession,
  ref: string,
  marker: string,
): Promise<{ built: BuiltImage; result: RunResult }> {
  const built = await buildImage({ dir: path.join(session.work, `image-${marker}`), marker });
  const result = await session.crane(['push', built.dir, ref], `docker-vp-push-${marker}`);
  return { built, result };
}

async function tagsOf(repoName: string, image: string): Promise<string[]> {
  const res = await rawTagsList(repoName, adminCredential(), image);
  if (res.status === 404) {
    return [];
  }
  expect(res.status, 'tags/list').toBe(200);
  return (JSON.parse(res.body.toString('utf8')) as { tags?: string[] }).tags ?? [];
}

// @cloud-skip: the panel calls use the OS paths (no `{repoOwner}`); Repsy Cloud runs its own copy,
// `repsy-cloud/e2e/protocols-api/docker/version-policy.spec.ts`.
const TAGS = { tag: ['@settings', '@cloud-skip'] };

test.describe('docker > version policy (RPS-2785)', TAGS, () => {
  test.setTimeout(240_000);

  test('docker > a SemVer policy refuses a crane push of tag 1.0 with 403 DENIED and accepts tag 1.0.1', async ({
    seeder,
  }) => {
    const repoName = await newDockerRepo(seeder);
    const image = `e2e-${seeder.runId}-vp`;
    await setVersionPolicy(seeder, repoName, { policy: VersionPolicy.SEMVER });
    const session = await openCrane(`docker-vp-semver-${seeder.runId}`);

    const refused = await push(session, imageRef(repoName, image, '1.0'), 'refused');
    expect(
      refused.result.exitCode,
      `crane push :1.0 is refused: ${refused.result.stdout}`,
    ).not.toBe(0);
    expect(refused.result.stderr, 'crane prints the registry answer').toContain('DENIED');

    // The same manifest PUT, raw: the status and the OCI error the client got.
    const raw = await rawPutManifest(
      repoName,
      adminCredential(),
      image,
      '1.0',
      refused.built.manifestBytes,
      refused.built.manifestMediaType,
    );
    expect(raw.status, 'manifest PUT by a tag the policy refuses').toBe(403);
    const error = ociErrorOf(raw.body);
    expect(error?.code, 'OCI error code').toBe('DENIED');
    expect(JSON.stringify(error), 'the Repsy code').toContain(ERROR_CODES.VERSION_POLICY_VIOLATED);
    expect(await tagsOf(repoName, image), 'nothing stored under the refused tag').not.toContain(
      '1.0',
    );

    const accepted = await push(session, imageRef(repoName, image, '1.0.1'), 'accepted');
    expect(accepted.result.exitCode, `crane push :1.0.1: ${accepted.result.stderr}`).toBe(0);
    const stored = await rawGetManifest(repoName, adminCredential(), image, '1.0.1');
    expect(stored.status, 'manifest by the accepted tag').toBe(200);
    expect(stored.digestHeader, 'the pushed manifest').toBe(accepted.built.manifestDigest);
  });

  test('docker > an exempt tag, a push by digest and a re-push of an existing tag pass a SemVer policy, and a new non-SemVer tag does not', async ({
    seeder,
  }) => {
    const repoName = await newDockerRepo(seeder);
    const image = `e2e-${seeder.runId}-vp-exempt`;
    const session = await openCrane(`docker-vp-exempt-${seeder.runId}`);

    // `dev` exists before the policy is set.
    const dev = await push(session, imageRef(repoName, image, 'dev'), 'dev-first');
    expect(dev.result.exitCode, `crane push :dev before the policy: ${dev.result.stderr}`).toBe(0);

    await setVersionPolicy(seeder, repoName, {
      policy: VersionPolicy.SEMVER,
      exemptTags: 'latest',
      allowOverride: true,
    });
    const settings = await callOperation('getRepoSettings', { repoName });
    expect(settings.json, 'the stored policy').toMatchObject({
      versionPolicy: VersionPolicy.SEMVER,
      versionPolicyExemptTags: ['latest'],
    });

    const latest = await push(session, imageRef(repoName, image, 'latest'), 'latest');
    expect(latest.result.exitCode, `crane push :latest (exempt): ${latest.result.stderr}`).toBe(0);

    const devAgain = await push(session, imageRef(repoName, image, 'dev'), 'dev-again');
    expect(
      devAgain.result.exitCode,
      `crane push to the existing tag :dev: ${devAgain.result.stderr}`,
    ).toBe(0);
    const devStored = await rawGetManifest(repoName, adminCredential(), image, 'dev');
    expect(devStored.digestHeader, ':dev now names the re-pushed image').toBe(
      devAgain.built.manifestDigest,
    );

    const digestOnly = await buildImage({
      dir: path.join(session.work, 'image-by-digest'),
      marker: 'by-digest',
    });
    const byDigestPush = await session.crane(
      [
        'push',
        digestOnly.dir,
        byDigest(imageRef(repoName, image, 'unused'), digestOnly.manifestDigest),
      ],
      'docker-vp-push-by-digest',
    );
    expect(byDigestPush.exitCode, `crane push by digest: ${byDigestPush.stderr}`).toBe(0);
    const byDigestStored = await rawGetManifest(
      repoName,
      adminCredential(),
      image,
      digestOnly.manifestDigest,
    );
    expect(byDigestStored.status, 'manifest by the pushed digest').toBe(200);

    const nightly = await push(session, imageRef(repoName, image, 'nightly'), 'nightly');
    expect(nightly.result.exitCode, 'a new tag that is not SemVer is still refused').not.toBe(0);
    expect(await tagsOf(repoName, image), 'the tags').toEqual(['dev', 'latest']);

    // An empty string clears the exempt tags: latest is checked again.
    await setVersionPolicy(seeder, repoName, { policy: VersionPolicy.SEMVER, exemptTags: '' });
    const cleared = await callOperation('getRepoSettings', { repoName });
    expect(cleared.json, 'no exempt tags').toMatchObject({ versionPolicyExemptTags: [] });
    const newImage = `${image}-2`;
    const latestRefused = await push(session, imageRef(repoName, newImage, 'latest'), 'latest-2');
    expect(latestRefused.result.exitCode, 'latest is no longer exempt').not.toBe(0);
  });

  test('docker > invalid version policy settings are refused with 400 and leave the stored policy as it was', async ({
    seeder,
  }) => {
    const repoName = await newDockerRepo(seeder);
    await setVersionPolicy(seeder, repoName, {
      policy: VersionPolicy.CALVER,
      pattern: 'YYYY.0M.MICRO',
    });
    const update = (body: Record<string, unknown>, name = repoName) =>
      callOperation('updateRepoSettings', { repoName: name }, { body });

    expectFailure(
      'updateRepoSettings',
      await update({ versionPolicy: VersionPolicy.SEMVER, versionPattern: 'YYYY' }),
      400,
      ERROR_CODES.VERSION_POLICY_PATTERN_INVALID,
    );
    expectFailure(
      'updateRepoSettings',
      await update({ versionPolicy: VersionPolicy.REGEX }),
      400,
      ERROR_CODES.VERSION_POLICY_PATTERN_INVALID,
    );
    expectFailure(
      'updateRepoSettings',
      await update({ versionPolicy: VersionPolicy.CALVER, versionPattern: 'YYYY.NOPE' }),
      400,
      ERROR_CODES.VERSION_POLICY_PATTERN_INVALID,
    );
    expectFailure(
      'updateRepoSettings',
      await update({ versionPolicyExemptTags: 'latest, -bad' }),
      400,
      ERROR_CODES.VERSION_POLICY_EXEMPT_TAGS_INVALID,
    );
    const npmRepo = await seeder.createRepo(RepoType.NPM);
    expectFailure(
      'updateRepoSettings',
      await update({ versionPolicyExemptTags: 'latest' }, npmRepo.name),
      400,
      ERROR_CODES.VERSION_POLICY_EXEMPT_TAGS_INVALID,
    );

    const stored = await callOperation('getRepoSettings', { repoName });
    expect(stored.json, 'the stored policy is unchanged').toMatchObject({
      versionPolicy: VersionPolicy.CALVER,
      versionPattern: 'YYYY.0M.MICRO',
    });
  });
});
