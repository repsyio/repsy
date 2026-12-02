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
 * Pull by digest only (RPS-2784): the Docker repo setting `digestOnlyPull`. With it on, a manifest is served by
 * digest only: the real `crane pull` of a tag and a manifest GET or HEAD by tag are refused with 403 OCI `DENIED`
 * (`dockerPullByTagDisabled`), a pull by digest works, and pushes and `tags/list` are not affected. The setting is
 * read back from `GET .../settings` and `GET .../permissions` (the panel reads the second to build its pull
 * command), and any other repo type refuses it with 400 `digestOnlyPullUnsupported`.
 */
import path from 'node:path';

import { callOperation, expectFailure } from '../../src/api/contract-checks.js';
import { RepoType } from '../../src/api/panel-api.js';
import { craneEnv, readResolvedImage, renderDockerConfig } from '../../src/clients/docker.js';
import { byDigest, newDockerRepo } from '../../src/clients/docker-client-tests.js';
import { buildImage, type BuiltImage } from '../../src/clients/docker-image.js';
import {
  adminCredential,
  imageRef,
  ociErrorOf,
  rawGetManifest,
  rawHeadManifest,
} from '../../src/clients/docker-raw.js';
import { isolatedWorkDir, run, type RunResult } from '../../src/clients/exec.js';
import { env } from '../../src/env.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';

/** crane's own plain-HTTP switch (`docker.ts`): needed only for a remote plain-HTTP host. */
const CRANE_INSECURE = env.insecureRegistry ? ['--insecure'] : [];
const TAG = 'v1';

interface CraneSession {
  work: string;
  crane(args: string[], label: string): Promise<RunResult>;
}

/** One isolated crane home with the admin's credentials. */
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

async function pushImage(session: CraneSession, ref: string, marker: string): Promise<BuiltImage> {
  const built = await buildImage({ dir: path.join(session.work, `image-${marker}`), marker });
  const pushed = await session.crane(['push', built.dir, ref], `digest-only-push-${marker}`);
  expect(pushed.exitCode, `crane push ${ref}: ${pushed.stderr}`).toBe(0);
  return built;
}

async function storedDigestOnlyPull(repoName: string) {
  const settings = await callOperation('getRepoSettings', { repoName });
  expect(settings.status, settings.text).toBe(200);
  const permissions = await callOperation('getRepoPermissions', { repoName });
  expect(permissions.status, permissions.text).toBe(200);
  return {
    settings: (settings.json as { digestOnlyPull?: boolean }).digestOnlyPull,
    permissions: (permissions.json as { digestOnlyPull?: boolean }).digestOnlyPull,
  };
}

// @cloud-skip: the panel calls use the OS paths (no `{repoOwner}`); Repsy Cloud runs its own copy,
// `repsy-cloud/e2e/protocols-api/docker/digest-only-pull.spec.ts`.
const TAGS = { tag: ['@settings', '@cloud-skip'] };

test.describe('docker > pull by digest only (RPS-2784)', TAGS, () => {
  test.setTimeout(240_000);

  test('docker > digestOnlyPull round-trips through settings and permissions and is refused for an npm repo', async ({
    seeder,
  }) => {
    const repoName = await newDockerRepo(seeder);
    expect(await storedDigestOnlyPull(repoName), 'off by default').toEqual({
      settings: false,
      permissions: false,
    });

    await seeder.setSettings(repoName, { digestOnlyPull: true });
    expect(await storedDigestOnlyPull(repoName), 'switched on').toEqual({
      settings: true,
      permissions: true,
    });

    // A PUT without the field keeps it.
    await seeder.setSettings(repoName, { allowOverride: true });
    expect((await storedDigestOnlyPull(repoName)).settings, 'kept by a PUT that omits it').toBe(
      true,
    );

    await seeder.setSettings(repoName, { digestOnlyPull: false });
    expect(await storedDigestOnlyPull(repoName), 'switched off').toEqual({
      settings: false,
      permissions: false,
    });

    const npmRepo = await seeder.createRepo(RepoType.NPM);
    const refused = await callOperation(
      'updateRepoSettings',
      { repoName: npmRepo.name },
      { body: { digestOnlyPull: true } },
    );
    expectFailure('updateRepoSettings', refused, 400, ERROR_CODES.DIGEST_ONLY_PULL_UNSUPPORTED);
  });

  test('docker > with digestOnlyPull on, crane pulls by digest but not by tag, a manifest GET or HEAD by tag is 403 DENIED, and push and tags/list still work', async ({
    seeder,
  }) => {
    const repoName = await newDockerRepo(seeder);
    const image = `e2e-${seeder.runId}-digest-only`;
    const ref = imageRef(repoName, image, TAG);
    await seeder.setSettings(repoName, { digestOnlyPull: true });

    // A push is not affected.
    const session = await openCrane(`docker-digest-only-${seeder.runId}`);
    const built = await pushImage(session, ref, 'first');

    // The real client is refused by tag, and says how to pull instead.
    const byTag = await session.crane(
      ['pull', '--format=oci', ref, path.join(session.work, 'by-tag')],
      'digest-only-pull-tag',
    );
    expect(byTag.exitCode, `crane pull by tag is refused: ${byTag.stdout}`).not.toBe(0);
    expect(byTag.stderr, 'crane prints the registry answer').toContain('DENIED');
    expect(byTag.stderr, 'the answer names the digest-only rule').toMatch(/by digest only/i);

    const getByTag = await rawGetManifest(repoName, adminCredential(), image, TAG);
    expect(getByTag.status, 'manifest GET by tag').toBe(403);
    expect(ociErrorOf(getByTag.body)?.code, 'OCI error code').toBe('DENIED');
    const headByTag = await rawHeadManifest(repoName, adminCredential(), image, TAG);
    expect(headByTag.status, 'manifest HEAD by tag').toBe(403);

    // By digest it works, and the client gets the very manifest it pushed.
    const pulledDir = path.join(session.work, 'by-digest');
    const byDigestPull = await session.crane(
      ['pull', '--format=oci', byDigest(ref, built.manifestDigest), pulledDir],
      'digest-only-pull-digest',
    );
    expect(byDigestPull.exitCode, `crane pull by digest: ${byDigestPull.stderr}`).toBe(0);
    expect((await readResolvedImage(pulledDir))?.hex, 'the pushed manifest').toBe(
      built.manifestDigest.replace('sha256:', ''),
    );
    const headByDigest = await rawHeadManifest(
      repoName,
      adminCredential(),
      image,
      built.manifestDigest,
    );
    expect(headByDigest.status, 'manifest HEAD by digest').toBe(200);

    // A second tag can still be pushed, and tags/list (crane ls) lists both.
    await pushImage(session, imageRef(repoName, image, 'v2'), 'second');
    const listed = await session.crane(
      ['ls', ref.slice(0, ref.lastIndexOf(':'))],
      'digest-only-ls',
    );
    expect(listed.exitCode, `crane ls: ${listed.stderr}`).toBe(0);
    expect(listed.stdout.split('\n').filter(Boolean), 'tags/list').toEqual([TAG, 'v2']);

    // Switched off again, the tag pulls.
    await seeder.setSettings(repoName, { digestOnlyPull: false });
    const again = await session.crane(
      ['pull', '--format=oci', ref, path.join(session.work, 'by-tag-again')],
      'digest-only-pull-tag-again',
    );
    expect(again.exitCode, `crane pull by tag once the setting is off: ${again.stderr}`).toBe(0);
  });
});
