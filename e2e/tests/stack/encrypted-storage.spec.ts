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
 * RPS-2954 (E13, epic RPS-2948): Repsy OS on encrypted Repsy Cloud storage, against the stack of
 * `./run.sh local up --encrypted` (docker-compose.stack-encrypted.yml, README.md "Encrypted storage leg"): the
 * Repsy Cloud storage plugin with `STORAGE_BACKEND=repsy-cloud`, MinIO in place of B2 and a stub of Repsy
 * Cloud's `POST /api/storage/credentials`. The `@smoke` specs of the protocol runners prove the clients on this
 * stack; this file proves what only the stack shows, with the real clients (`mvn`, `npm`, `crane`):
 *
 *  1. the raw bucket holds ciphertext only: every object is under the account prefix, no name below a
 *     repository is a plaintext name, and no object contains the plaintext of a file Repsy stored;
 *  2. a read-only key (an account over its disk limit): uploads are refused with 403 `diskUsageExceeded`,
 *     downloads keep working, and uploads work again with a read-write key;
 *  3. Repsy Cloud unreachable: while the key Repsy holds is valid nothing changes; once it is stale Repsy
 *     answers 503 with `Retry-After`; it recovers by itself when Repsy Cloud is back, and it also starts
 *     while Repsy Cloud is unreachable;
 *  4. a wrong master key at startup: Repsy does not start and says why; the right key starts it again;
 *  5. master key rotation (`STORAGE_ENCRYPT_KEY_PREVIOUS`): the repository keys are rewrapped at startup,
 *     the old key alone no longer starts Repsy, everything stays readable; the spec rotates back after;
 *  6. the recovery file on a new install: the local disk is lost and the master key is not given; Repsy does
 *     not start, and the recovery file copied to the key file's place restores it, everything readable.
 *
 * Serial, one worker, the stack runner: it recreates the Repsy container and stops the stub, so it runs LAST in
 * the leg and never next to another runner. `@encrypted`: it skips itself without the overlay
 * (`REPSY_E2E_ENCRYPTED=1 ./run.sh test --protocol stack --grep @encrypted`).
 */
import { randomBytes } from 'node:crypto';

import { createPanelBackend, loginPanel } from '../../src/api/backend-registry.js';
import { type PanelBackend, RepoType } from '../../src/api/panel-backend.js';
import { dockerAdapter } from '../../src/clients/docker.js';
import {
  findServiceContainer,
  masterKeyId,
  recreateRepsyUnwaited,
  setCloudKeyMode,
  setCloudReachable,
  stackMasterKey,
  startRepsy,
  VAULT_PREFIX,
  vaultSnapshot,
  writeOwnerOnlyFile,
} from '../../src/clients/encrypted-storage.js';
import { mavenAdapter } from '../../src/clients/maven-adapter.js';
import { npmAdapter } from '../../src/clients/npm.js';
import {
  currentComposeFiles,
  logLinesContaining,
  restartRepsy,
  type ComposeFiles,
} from '../../src/clients/stack.js';
import { ADMIN, consume, publishInto, type Package } from '../../src/clients/stack-packages.js';
import { env } from '../../src/env.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { repoUrl } from '../../src/repo-url.js';
import type { ProtocolAdapter } from '../../src/scenarios/adapter.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import { perTestRunId } from '../../src/seed/run-id.js';
import { Seeder } from '../../src/seed/seeder.js';
import { optedIn } from '../../src/stack-overlays.js';
import { target } from '../../src/target.js';

/** Where Repsy keeps a master key generated in the panel, and so where a recovery file restores it. */
const KEY_FILE = '/app/data/storage/keys/storage-master-key.txt';
/**
 * The plaintext part of a deleted object's name, `<type>/trash/<date>/<timestamp>/` before `<repo id>/<encrypted path>`
 * (until RPS-2979). Replaced by `<type>/`, the name reads like a live object's.
 */
const TRASH_PREFIX = /^([^/]+)\/trash\/\d{4}-\d{2}-\d{2}\/[^/]+\//;
/** How long a change of the key (read-only, stale) may take to show: the stub's key lives 75 s. */
const KEY_CHANGE_TIMEOUT_MS = 120_000;
const POLL = { timeout: KEY_CHANGE_TIMEOUT_MS, intervals: [1_000, 2_000, 3_000] };

let panelApi: PanelBackend;
let seeder: Seeder;
let originalStack: ComposeFiles;
/** The master key Repsy runs on: the stack's, until the rotation case retires it. */
let activeKey = '';
let packages: Package[] = [];
/** The Maven repo of the marker file and of the raw uploads of the read-only case. */
let rawRepo: string;
let marker: { path: string; content: string; needle: string };

function basicAdmin(): string {
  return `Basic ${Buffer.from(`${env.adminUsername}:${env.adminPassword}`).toString('base64')}`;
}

/** A raw Maven PUT of `content` to `path` of the raw repo, as the admin; the HTTP status, error code and `Retry-After`. */
async function putFile(
  path: string,
  content: string,
): Promise<{ status: number; code?: string; retryAfter: string | null }> {
  const res = await fetch(repoUrl(rawRepo, path), {
    method: 'PUT',
    headers: { Authorization: basicAdmin(), 'Content-Type': 'application/octet-stream' },
    body: content,
  });
  const text = await res.text();
  let code: string | undefined;
  try {
    const body = JSON.parse(text) as { code?: string; msgId?: string };
    code = body.code ?? body.msgId;
  } catch {
    code = undefined;
  }
  return { status: res.status, code, retryAfter: res.headers.get('retry-after') };
}

let probeCount = 0;

/**
 * A storage call that always reaches the bucket: the upload of a new file. A download proves nothing here, because
 * the plugin keeps a read cache (1 GB by default) and answers a file it read before without the bucket.
 */
async function putProbe(): Promise<{ status: number; retryAfter: string | null; stored: boolean }> {
  probeCount += 1;
  const artifact = `probe-${seeder.runId}`;
  const version = `1.0.${probeCount}`;
  const put = await putFile(
    `io/repsy/e2e/${artifact}/${version}/${artifact}-${version}.jar`,
    'probe',
  );
  return { ...put, stored: put.status === 200 || put.status === 201 };
}

/** A raw GET of the marker file: the status, the `Retry-After` header and whether the bytes are the marker's. */
async function getMarker(): Promise<{
  status: number;
  retryAfter: string | null;
  intact: boolean;
}> {
  const res = await fetch(repoUrl(rawRepo, marker.path), {
    headers: { Authorization: basicAdmin() },
  });
  const body = await res.text();
  return {
    status: res.status,
    retryAfter: res.headers.get('retry-after'),
    intact: res.status === 200 && body === marker.content,
  };
}

async function relogin(): Promise<void> {
  await panelApi.login(env.adminUsername, env.adminPassword);
}

/** Every package (real client, admin and deploy token) and the marker file read back byte for byte. */
async function expectEverythingReadable(when: string): Promise<void> {
  for (const pkg of packages) {
    await consume(pkg, ADMIN, when);
    await consume(pkg, pkg.token, when);
  }
  expect((await getMarker()).intact, `${when}: the marker file reads back`).toBe(true);
}

/**
 * The names the clients sent: the segments of the marker's path, the repositories, the parts of every package
 * name (three characters or more, so a two-letter segment of a cipher name is no false hit) and the versions.
 */
function plaintextNames(): Set<string> {
  const names = new Set<string>([...marker.path.split('/'), rawRepo]);
  for (const pkg of packages) {
    const { packageName, version } = pkg.world.publishTarget;
    names.add(pkg.world.repoName);
    names.add(version);
    packageName
      .split(/[/:@.]/)
      .filter((part) => part.length >= 3)
      .forEach((part) => names.add(part));
  }
  return names;
}

async function publish(adapter: ProtocolAdapter, repoType: RepoType): Promise<Package> {
  const repo = await seeder.createRepo(repoType, { privateRepo: true });
  const token = await seeder.createToken(repo.name, { readOnly: false });
  return publishInto(adapter, seeder.runId, repo.name, {
    username: token.username,
    password: token.token,
  });
}

/** `GET /api/storage-encryption` as the admin: the state and the id of the active master key. */
async function encryptionInfo(): Promise<{ state?: string; keyId?: string; source?: string }> {
  const res = await panelApi.rawRequest('GET', '/api/storage-encryption');
  expect(res.status, 'GET /api/storage-encryption').toBe(200);
  return res.body as { state?: string; keyId?: string; source?: string };
}

/** Recreates Repsy with `key` (and `previous`), expecting it to come up healthy, and signs in again. */
async function startWithKeys(key: string, previous = ''): Promise<void> {
  const outcome = await recreateRepsyUnwaited({
    files: originalStack,
    env: {
      REPSY_E2E_STORAGE_ENCRYPT_KEY: key,
      REPSY_E2E_STORAGE_ENCRYPT_KEY_PREVIOUS: previous,
    },
  });
  // A start that fails says why in the assertion: the ERROR lines of Repsy's log (key ids only, never a key).
  const why =
    outcome.state === 'healthy'
      ? ''
      : (await logLinesContaining(outcome.container, 'ERROR')).slice(-5).join('\n');
  expect(outcome.state, `Repsy starts with the key${why ? `: ${why}` : ''}`).toBe('healthy');
  await relogin();
}

/** Recreates Repsy with `env` and expects its start to fail with a log line matching `reason`. */
async function expectStartRefused(
  envVars: Record<string, string>,
  reason: string,
  renewVolumes = false,
): Promise<string> {
  const outcome = await recreateRepsyUnwaited({ files: originalStack, env: envVars, renewVolumes });
  expect(outcome.state, `Repsy does not start (${reason})`).toBe('exited');
  expect(
    await logLinesContaining(outcome.container, reason),
    `the log says why: "${reason}"`,
  ).not.toHaveLength(0);
  return outcome.container;
}

test.describe.serial(
  'Repsy OS on encrypted Repsy Cloud storage (RPS-2954)',
  { tag: ['@encrypted', '@local-only', '@cloud-skip'] },
  () => {
    test.skip(
      !optedIn('encrypted'),
      'needs the encrypted storage overlay: ./run.sh local up --encrypted, REPSY_E2E_ENCRYPTED=1',
    );
    test.skip(
      !target.ownsStack || target.isRemote,
      'needs docker access to a stack this harness owns',
    );
    test.describe.configure({ timeout: 420_000 });

    test.beforeAll(async () => {
      test.setTimeout(600_000);
      originalStack = await currentComposeFiles();
      activeKey = stackMasterKey();
      panelApi = await createPanelBackend();
      await relogin();
      seeder = new Seeder(panelApi, perTestRunId(env.runId, 36, 1));
      packages = [
        await publish(mavenAdapter, RepoType.MAVEN),
        await publish(npmAdapter, RepoType.NPM),
        await publish(dockerAdapter, RepoType.DOCKER),
      ];
      rawRepo = (await seeder.createRepo(RepoType.MAVEN, { privateRepo: true })).name;
      // A plaintext no cipher would produce by chance, long enough that a hit is not a coincidence.
      const needle = `RPS2954-PLAINTEXT-${seeder.runId}-${randomBytes(8).toString('hex')}`;
      const version = '1.0.0';
      const artifact = `marker-${seeder.runId}`;
      marker = {
        needle,
        content: `${needle}\n`.repeat(64),
        path: `io/repsy/e2e/${artifact}/${version}/${artifact}-${version}.jar`,
      };
      const put = await putFile(marker.path, marker.content);
      expect([200, 201], `PUT ${marker.path}`).toContain(put.status);
    });

    test.afterAll(async () => {
      test.setTimeout(420_000);
      // A failed case may have left the stub stopped or read-only, or Repsy on another key or not running.
      await setCloudReachable(true);
      await setCloudKeyMode('rw');
      // Not restoreStack: it needs a running container, and a failed case may have left Repsy exited.
      await startWithKeys(activeKey);
      await seeder.cleanup();
    });

    test('the bucket holds ciphertext only, under the account prefix', async () => {
      const repsy = await findServiceContainer('repsy');
      expect(
        await logLinesContaining(repsy, 'Repsy Cloud storage: endpoint'),
        'the plugin took its storage location from the credentials endpoint',
      ).not.toHaveLength(0);

      const snapshot = await vaultSnapshot(marker.needle);
      expect(snapshot.keys.length, 'the bucket holds the published objects').toBeGreaterThan(0);
      const outside = snapshot.keys.filter((key) => !key.startsWith(VAULT_PREFIX));
      expect(outside, `every object is under the account prefix ${VAULT_PREFIX}`).toEqual([]);
      expect(
        snapshot.objectsContaining,
        'no object holds the plaintext of the marker file',
      ).toEqual([]);

      // The layout is <prefix><type>/<repo id>/<encrypted path...> (the plugin's S3 layout; the type and the
      // repository id are not secret, the repository NAME is never in the bucket). Below the repository, every
      // segment is an AES-SIV name or a keyed hash: none is a name a client sent.
      // A deleted file moves to <type>/trash/<date>/<timestamp>/<repo id>/<encrypted path...>: that trash prefix is
      // plaintext (the repository type and the deletion time) until RPS-2979 encrypts it; then drop TRASH_PREFIX
      // and check every segment again. What follows the prefix is checked like any other stored path.
      const plaintext = plaintextNames();
      const leaks = snapshot.keys.filter((key) => {
        const segments = key.slice(VAULT_PREFIX.length).replace(TRASH_PREFIX, '$1/').split('/');
        return segments
          .slice(2)
          .some((segment) => plaintext.has(segment) || segment.includes(marker.needle));
      });
      expect(leaks, 'no stored path below a repository carries a plaintext name').toEqual([]);
      const repoNames = [rawRepo, ...packages.map((pkg) => pkg.world.repoName)];
      expect(
        snapshot.keys.filter((key) => repoNames.some((name) => key.includes(name))),
        'no stored path carries a repository name',
      ).toEqual([]);
    });

    test('a read-only key refuses uploads with diskUsageExceeded and keeps downloads working', async () => {
      await setCloudKeyMode('ro');
      let attempt = 0;
      await expect
        .poll(
          async () => {
            attempt += 1;
            const put = await putFile(
              `io/repsy/e2e/ro-${seeder.runId}/1.0.${attempt}/ro-${seeder.runId}-1.0.${attempt}.jar`,
              'x',
            );
            return { status: put.status, code: put.code };
          },
          { ...POLL, message: 'an upload is refused once Repsy holds the read-only key' },
        )
        .toEqual({ status: 403, code: ERROR_CODES.DISK_USAGE_EXCEEDED });
      await expectEverythingReadable('with a read-only key');

      await setCloudKeyMode('rw');
      await expect
        .poll(
          async () => {
            attempt += 1;
            const put = await putFile(
              `io/repsy/e2e/rw-${seeder.runId}/1.0.${attempt}/rw-${seeder.runId}-1.0.${attempt}.jar`,
              'x',
            );
            // A Maven PUT answers 200 or 201 (the marker upload above accepts both).
            return put.status === 200 || put.status === 201;
          },
          { ...POLL, message: 'uploads work again with a read-write key' },
        )
        .toBe(true);
    });

    test('Repsy Cloud unreachable: the held key keeps working, a stale one answers 503 until it is back', async () => {
      await setCloudReachable(false);
      // The key Repsy holds was issued at most 15 s ago and lives 75 s: nothing changes yet.
      expect((await putProbe()).stored, 'right after Repsy Cloud went away').toBe(true);
      await expect
        .poll(async () => (await putProbe()).status, {
          ...POLL,
          message: 'once the key is stale, storage calls answer 503',
        })
        .toBe(503);
      const unavailable = await putProbe();
      expect(Number(unavailable.retryAfter), '503 carries Retry-After').toBeGreaterThan(0);

      await setCloudReachable(true);
      await expect
        .poll(async () => (await putProbe()).stored, {
          ...POLL,
          message: 'Repsy recovers by itself once Repsy Cloud answers again',
        })
        .toBe(true);
      await expectEverythingReadable('after Repsy Cloud came back');
    });

    test('Repsy starts while Repsy Cloud is unreachable and serves once it is back', async () => {
      await setCloudReachable(false);
      await restartRepsy();
      await relogin();
      expect((await putProbe()).status, 'no key yet: 503').toBe(503);
      await setCloudReachable(true);
      await expect
        .poll(async () => (await putProbe()).stored, {
          ...POLL,
          message: 'the first key comes as soon as Repsy Cloud answers',
        })
        .toBe(true);
    });

    test('a wrong master key at startup: Repsy does not start; the right key starts it', async () => {
      const wrong = randomBytes(32).toString('base64');
      await expectStartRefused(
        { REPSY_E2E_STORAGE_ENCRYPT_KEY: wrong },
        'The storage master key is wrong',
      );
      await startWithKeys(stackMasterKey());
      expect((await encryptionInfo()).keyId).toBe(masterKeyId(stackMasterKey()));
      await expectEverythingReadable('after the start with the right key');
    });

    // A rotation retires the stack's key for good: a retired key id never comes back, so there is no rotating back.
    // The cases after it run on the new key, and the stack ends on a key only this spec knew:
    // `./run.sh local down --encrypted` before the next run (README "Encrypted storage leg").
    test('master key rotation with STORAGE_ENCRYPT_KEY_PREVIOUS rewraps the keys; the old key no longer starts Repsy', async () => {
      const original = activeKey;
      const next = randomBytes(32).toString('base64');

      await startWithKeys(next, original);
      activeKey = next;
      expect((await encryptionInfo()).keyId, 'the new key is active').toBe(masterKeyId(next));
      await expectEverythingReadable('right after the rotation');

      await startWithKeys(next);
      await expectEverythingReadable('with the new key alone');

      await expectStartRefused(
        { REPSY_E2E_STORAGE_ENCRYPT_KEY: original },
        'The storage master key is wrong',
      );
      await startWithKeys(next);
      expect((await encryptionInfo()).keyId).toBe(masterKeyId(next));
    });

    test('the recovery file restores a new install whose local disk was lost', async () => {
      const session = await loginPanel(env.adminUsername, env.adminPassword);
      const res = await fetch(`${env.apiBaseUrl}/api/storage-encryption/recovery-file`, {
        headers: { Authorization: `Bearer ${session.token}` },
      });
      expect(res.status, 'GET the recovery file').toBe(200);
      expect(res.headers.get('cache-control') ?? '', 'the recovery file is not cached').toContain(
        'no-store',
      );
      const recoveryFile = await res.text();
      expect(recoveryFile, 'the file names the active key').toContain(masterKeyId(activeKey));

      // The new install: a fresh /app/data, no STORAGE_ENCRYPT_KEY. The database and the bucket are the old ones.
      const container = await expectStartRefused(
        { REPSY_E2E_STORAGE_ENCRYPT_KEY: '' },
        'master key is missing',
        true,
      );

      // README "STORAGE_ENCRYPT_KEY_FILE": copying a recovery file there restores a lost installation.
      await writeOwnerOnlyFile(container, KEY_FILE, recoveryFile);
      const outcome = await startRepsy(container);
      expect(outcome.state, 'Repsy starts with the recovery file as its key file').toBe('healthy');
      await relogin();
      const info = await encryptionInfo();
      expect(info.keyId, 'the restored key is the one the installation was set up with').toBe(
        masterKeyId(activeKey),
      );
      await expectEverythingReadable('after the restore from the recovery file');
    });
  },
);
