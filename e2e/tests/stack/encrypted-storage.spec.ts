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
 * RPS-2984 adds what only the stack shows of the key management, the backup and the migration:
 *
 *  7. master key rotation in the panel (`start-rotation`, `cancel-rotation`, `confirm-rotation` with the
 *     checksum of the new key's recovery file): the repository keys are rewrapped, the key file holds the new
 *     key, so a restart starts on it, and a key from the environment is refused;
 *  8. the rekey of one repository: every object, its trash included, is under a new name, none is lost, and
 *     everything stays readable;
 *  9. a deleted repository: its objects wait in the trash with their keys, and once the trash window ends its
 *     objects are erased and its keys shredded (the window is ended in the database: it is a day at least);
 * 10. an encrypted database backup in Repsy Cloud storage, restored into an empty install (a new database and
 *     local disk, the old bucket): everything readable;
 * 11. the migration of a populated plaintext install on the local disk to encrypted Repsy Cloud storage: after
 *     the switch it serves everything from the bucket, which holds ciphertext only.
 *
 * Serial, one worker, the stack runner: it recreates the Repsy container, stops the stub and replaces the
 * database (10 and 11 end with an install the spec made, on the same bucket), so it runs LAST in
 * the leg and never next to another runner. `@encrypted`: it skips itself without the overlay
 * (`REPSY_E2E_ENCRYPTED=1 ./run.sh test --protocol stack --grep @encrypted`).
 */
import { randomBytes } from 'node:crypto';

import { createPanelBackend, loginPanel } from '../../src/api/backend-registry.js';
import { type PanelBackend, RepoType } from '../../src/api/panel-backend.js';
import { dockerAdapter } from '../../src/clients/docker.js';
import {
  backupKeys,
  emptyDatabase,
  findServiceContainer,
  keysOfRepo,
  masterKeyId,
  parseRecoveryFile,
  querySql,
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
/** The repos of the plaintext install of the migration case (RPS-2984), deleted after the spec. */
let migrationSeeder: Seeder | undefined;
/** A UUID, a plain string so it can go into SQL. */
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

function basicAdmin(): string {
  return `Basic ${Buffer.from(`${env.adminUsername}:${env.adminPassword}`).toString('base64')}`;
}

/** A raw Maven PUT of `content` to `path` of the raw repo, as the admin; the HTTP status, error code and `Retry-After`. */
async function putFile(
  path: string,
  content: string,
  repo = rawRepo,
): Promise<{ status: number; code?: string; retryAfter: string | null }> {
  const res = await fetch(repoUrl(repo, path), {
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

/** A raw GET of `path` of `repo` as the admin: the status and the body. */
async function getFile(path: string, repo = rawRepo): Promise<{ status: number; body: string }> {
  const res = await fetch(repoUrl(repo, path), { headers: { Authorization: basicAdmin() } });
  return { status: res.status, body: await res.text() };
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

async function publish(
  adapter: ProtocolAdapter,
  repoType: RepoType,
  into: Seeder = seeder,
): Promise<Package> {
  const repo = await into.createRepo(repoType, { privateRepo: true });
  const token = await into.createToken(repo.name, { readOnly: false });
  return publishInto(adapter, into.runId, repo.name, {
    username: token.username,
    password: token.token,
  });
}

interface EncryptionInfo {
  enabled?: boolean;
  state?: string;
  keyId?: string;
  pendingKeyId?: string;
  source?: string;
}

/** `GET /api/storage-encryption` as the admin: the state and the id of the active master key. */
async function encryptionInfo(): Promise<EncryptionInfo> {
  const res = await panelApi.rawRequest('GET', '/api/storage-encryption');
  expect(res.status, 'GET /api/storage-encryption').toBe(200);
  return res.body as EncryptionInfo;
}

/** The error code of a problem+json body (`code`, or the older `msgId`). */
function codeOf(body: unknown): string | undefined {
  const problem = body as { code?: string; msgId?: string } | undefined;
  return problem?.code ?? problem?.msgId;
}

/** A panel POST as the admin; the status and the body. */
async function panelPost(path: string, body?: unknown): Promise<{ status: number; body: unknown }> {
  return panelApi.rawRequest('POST', path, body);
}

/**
 * A panel GET as the admin that must answer 200; the body, without the `data` envelope of the routes that still
 * answer one (`GET /api/repos/{repoName}`).
 */
async function panelGet<T>(path: string): Promise<T> {
  const res = await panelApi.rawRequest('GET', path);
  expect(res.status, `GET ${path}`).toBe(200);
  const body = res.body as { data?: unknown } | undefined;
  return (body?.data ?? body) as T;
}

/** The recovery file Repsy answers now: of the active key, or of the new key of a rotation that waits for it. */
async function downloadRecoveryFile(): Promise<string> {
  const session = await loginPanel(env.adminUsername, env.adminPassword);
  const res = await fetch(`${env.apiBaseUrl}/api/storage-encryption/recovery-file`, {
    headers: { Authorization: `Bearer ${session.token}` },
  });
  expect(res.status, 'GET the recovery file').toBe(200);
  return res.text();
}

/**
 * The id of a repository, which names its directory in the bucket. No panel route answers it, so it is read from
 * the database (the name is one the seeder made: `e2e-` and letters, digits and dashes).
 */
async function repoIdOf(repoName: string): Promise<string> {
  expect(repoName, 'a seeded repository name').toMatch(/^[a-z0-9-]+$/);
  const rows = await querySql(`select id from repo where name = '${repoName}';`);
  expect(rows, `the id of ${repoName}`).toHaveLength(1);
  expect(rows[0]).toMatch(UUID);
  return rows[0];
}

/** The audit events of `action` recorded since `since` (newest first, one page). */
async function auditEventsSince(
  action: string,
  since: Date,
): Promise<{ targetName?: string; repoName?: string; outcome?: string }[]> {
  const page = await panelGet<{
    content?: { createdAt?: string; targetName?: string; repoName?: string; outcome?: string }[];
  }>(`/api/audit-events?action=${encodeURIComponent(action)}&size=100`);
  return (page.content ?? []).filter(
    (event) => event.createdAt !== undefined && new Date(event.createdAt) >= since,
  );
}

/** The wrapped keys of the repository `repoId` in the database, `<master key id>|<shred after>` each. */
async function repoKeyRows(repoId: string): Promise<string[]> {
  expect(repoId).toMatch(UUID);
  return querySql(
    `select coalesce(master_key_id, ''), coalesce(shred_after::text, '') from repo_storage_key where repo_id = '${repoId}';`,
  );
}

const DATABASE_BACKUPS = '/api/database-backups';
const STORAGE_MIGRATION = '/api/storage-migration';
const ROTATION = '/api/storage-encryption/actions';

/** Why a start failed, for an assertion message: the last ERROR lines of Repsy's log (key ids only, never a key). */
async function whyNot(outcome: { state: string; container: string }): Promise<string> {
  if (outcome.state === 'healthy') {
    return '';
  }
  return `: ${(await logLinesContaining(outcome.container, 'ERROR')).slice(-5).join('\n')}`;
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
      await migrationSeeder?.cleanup();
      // The repos of the first install are gone with its database after the restore and migration cases: 404s,
      // which cleanup() ignores.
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

      // The layout is <prefix><type>/<repo id>/<encrypted path...> (the plugin's S3 layout, deleted objects
      // included; the type and the repository id are not secret, the repository NAME is never in the bucket).
      // Below the repository, every segment is an AES-SIV name or a keyed hash: none is a name a client sent.
      const plaintext = plaintextNames();
      const leaks = snapshot.keys.filter((key) =>
        key
          .slice(VAULT_PREFIX.length)
          .split('/')
          .slice(2)
          .some((segment) => plaintext.has(segment) || segment.includes(marker.needle)),
      );
      expect(leaks, 'no stored path below a repository carries a plaintext name').toEqual([]);
      // RPS-2979: a deleted object lies in the trash inside its repository, under encrypted names, so it reads like
      // a live one. No key names the trash, the deletion date or the deletion time in plaintext.
      const trashed = snapshot.keys.filter((key) => {
        const segments = key.slice(VAULT_PREFIX.length).split('/');
        return (
          segments[1] === 'trash' || segments.some((segment) => /^\d{4}-\d{2}-\d{2}/.test(segment))
        );
      });
      expect(trashed, 'no stored path names the trash, a date or a time in plaintext').toEqual([]);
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

    // RPS-2984 from here on. The recovery case left Repsy on its key file, with no STORAGE_ENCRYPT_KEY: a key the
    // panel may rotate (RPS-2952).
    test('master key rotation in the panel: a cancelled rotation changes nothing, a confirmed one rewraps the keys', async () => {
      const before = await encryptionInfo();
      expect(before.keyId, 'Repsy runs on the key of the recovery file').toBe(
        masterKeyId(activeKey),
      );
      expect(before.pendingKeyId, 'no rotation waits').toBeUndefined();
      const since = new Date();

      const cancelled = await panelPost(`${ROTATION}/start-rotation`);
      expect(cancelled.status, 'start-rotation').toBe(200);
      const cancelledKeyId = (cancelled.body as EncryptionInfo).pendingKeyId;
      expect(cancelledKeyId, 'a new key waits for its recovery file').toMatch(/^mk-[0-9a-f]{16}$/);
      expect((cancelled.body as EncryptionInfo).keyId, 'the active key is unchanged').toBe(
        before.keyId,
      );
      const cancel = await panelPost(`${ROTATION}/cancel-rotation`);
      expect(cancel.status, 'cancel-rotation').toBe(200);
      expect((cancel.body as EncryptionInfo).pendingKeyId, 'no key waits any more').toBeUndefined();
      const notPending = await panelPost(`${ROTATION}/confirm-rotation`, {
        checksum: '0000-0000-0000',
      });
      expect(
        { status: notPending.status, code: codeOf(notPending.body) },
        'a confirm without a pending rotation',
      ).toEqual({ status: 409, code: ERROR_CODES.STORAGE_KEY_ROTATION_NOT_PENDING });

      const started = await panelPost(`${ROTATION}/start-rotation`);
      expect(started.status, 'start-rotation again').toBe(200);
      const pendingKeyId = (started.body as EncryptionInfo).pendingKeyId;
      expect(pendingKeyId, 'a second new key, not the cancelled one').not.toBe(cancelledKeyId);
      // While the rotation waits, the recovery file is the one of the new key.
      const recovery = parseRecoveryFile(await downloadRecoveryFile());
      expect(masterKeyId(recovery.masterKey), 'the recovery file holds the new key').toBe(
        pendingKeyId,
      );
      const mismatch = await panelPost(`${ROTATION}/confirm-rotation`, {
        checksum: recovery.checksum === '0000-0000-0000' ? '1111-1111-1111' : '0000-0000-0000',
      });
      expect(
        { status: mismatch.status, code: codeOf(mismatch.body) },
        'a wrong checksum rotates nothing',
      ).toEqual({ status: 400, code: ERROR_CODES.STORAGE_RECOVERY_CHECKSUM_MISMATCH });
      expect((await encryptionInfo()).keyId, 'still the old key').toBe(before.keyId);

      const confirmed = await panelPost(`${ROTATION}/confirm-rotation`, {
        checksum: recovery.checksum,
      });
      expect(confirmed.status, 'confirm-rotation with the checksum of the new key').toBe(200);
      const after = confirmed.body as EncryptionInfo;
      expect(after.keyId, 'the new key is active').toBe(pendingKeyId);
      expect(after.pendingKeyId, 'nothing waits any more').toBeUndefined();
      expect(after.source, 'a key of the panel').toBe('PANEL');
      activeKey = recovery.masterKey;
      expect(
        await querySql(
          `select count(*) from repo_storage_key where master_key_id = '${before.keyId ?? ''}';`,
        ),
        'no repository key is wrapped by the old key any more',
      ).toEqual(['0']);
      expect(
        await auditEventsSince('storage-key.rotate', since),
        'the rotation is audited',
      ).not.toHaveLength(0);
      await expectEverythingReadable('right after the rotation in the panel');

      // The key file now holds the new key: a restart starts on it.
      await restartRepsy();
      await relogin();
      expect((await encryptionInfo()).keyId, 'after a restart').toBe(masterKeyId(activeKey));
      await expectEverythingReadable('after a restart on the rotated key file');

      // With STORAGE_ENCRYPT_KEY the key belongs to the environment: the panel does not rotate it. The cases below
      // run on this key, from the environment.
      await startWithKeys(activeKey);
      const refused = await panelPost(`${ROTATION}/start-rotation`);
      expect(
        { status: refused.status, code: codeOf(refused.body) },
        'start-rotation of a key from the environment',
      ).toEqual({ status: 409, code: ERROR_CODES.STORAGE_MASTER_KEY_FROM_ENVIRONMENT });
    });

    test('a rekey of one repository moves every object, its trash included, to a new key', async () => {
      const repoId = await repoIdOf(rawRepo);
      // A deleted version: its file lies in the repository's trash, inside the repository (RPS-2979).
      const artifact = `trash-${seeder.runId}`;
      const deletedPath = `io/repsy/e2e/${artifact}/1.0.0/${artifact}-1.0.0.jar`;
      expect([200, 201], `PUT ${deletedPath}`).toContain(
        (await putFile(deletedPath, 'deleted before the rekey')).status,
      );
      // The POM makes the files a version the panel knows, and so one it deletes.
      const pom = [
        '<project xmlns="http://maven.apache.org/POM/4.0.0">',
        '  <modelVersion>4.0.0</modelVersion>',
        '  <groupId>io.repsy.e2e</groupId>',
        `  <artifactId>${artifact}</artifactId>`,
        '  <version>1.0.0</version>',
        '</project>',
      ].join('\n');
      const pomPath = deletedPath.replace(/\.jar$/, '.pom');
      expect([200, 201], `PUT ${pomPath}`).toContain((await putFile(pomPath, pom)).status);
      const session = await loginPanel(env.adminUsername, env.adminPassword);
      const deleted = await fetch(
        `${env.apiBaseUrl}/api/mvn/artifacts/${rawRepo}/io.repsy.e2e/${artifact}/versions/1.0.0`,
        { method: 'DELETE', headers: { Authorization: `Bearer ${session.token}` } },
      );
      expect(deleted.status, 'the version is deleted').toBe(204);
      expect((await getFile(deletedPath)).status, 'the deleted file is gone').toBe(404);

      const before = keysOfRepo(await vaultSnapshot(marker.needle), repoId);
      expect(before.length, 'the repository has objects in the bucket').toBeGreaterThan(0);
      const keyBefore = await panelGet<{ keyId?: string }>(`/api/repos/${rawRepo}/storage-key`);
      expect(keyBefore.keyId, 'the repository has a data key').toMatch(UUID);
      const since = new Date();

      const rekey = await panelPost(`/api/repos/${rawRepo}/storage-key/actions/rekey`);
      expect(rekey.status, 'the rekey is accepted').toBe(202);
      await expect
        .poll(
          async () =>
            (await panelGet<{ rekey?: { state?: string } }>(`/api/repos/${rawRepo}/storage-key`))
              .rekey?.state,
          { ...POLL, message: 'the rekey finishes' },
        )
        .toBe('DONE');
      const keyAfter = await panelGet<{
        keyId?: string;
        rekey?: { previousKeyId?: string; newKeyId?: string; movedObjects?: number };
      }>(`/api/repos/${rawRepo}/storage-key`);
      expect(keyAfter.keyId, 'a new data key').not.toBe(keyBefore.keyId);
      expect(keyAfter.rekey?.newKeyId).toBe(keyAfter.keyId);
      expect(keyAfter.rekey?.previousKeyId).toBe(keyBefore.keyId);
      expect(await repoKeyRows(repoId), 'the previous data key is deleted').toHaveLength(1);
      expect(
        await auditEventsSince('storage-key.rekey-finish', since),
        'the rekey is audited',
      ).not.toHaveLength(0);

      // The names of a repository are encrypted with its key: after the rekey none is left, and nothing is lost,
      // so the trash moved too (a trash left behind keeps old names; one dropped makes fewer objects).
      const after = keysOfRepo(await vaultSnapshot(marker.needle), repoId);
      expect(
        after.filter((key) => before.includes(key)),
        'no object is left under a name of the previous key',
      ).toEqual([]);
      expect(after, 'every object, the trash included, moved to the new key').toHaveLength(
        before.length,
      );
      await expectEverythingReadable('after the rekey of the raw repository');
      expect((await getFile(deletedPath)).status, 'the deleted file stays deleted').toBe(404);
    });

    test('a deleted repository: its trash waits with its keys, then its objects are erased and its keys shredded', async () => {
      const doomed = await seeder.createRepo(RepoType.MAVEN, { privateRepo: true });
      const repoId = await repoIdOf(doomed.name);
      const path = `io/repsy/e2e/doomed-${seeder.runId}/1.0.0/doomed-${seeder.runId}-1.0.0.jar`;
      expect([200, 201], `PUT ${path}`).toContain(
        (await putFile(path, 'shredded later', doomed.name)).status,
      );
      const stored = keysOfRepo(await vaultSnapshot(marker.needle), repoId);
      expect(stored.length, 'the repository has objects in the bucket').toBeGreaterThan(0);
      const live = await repoKeyRows(repoId);
      expect(live, 'one data key, wrapped by the master key, no shredding planned').toEqual([
        `${masterKeyId(activeKey)}|`,
      ]);
      const since = new Date();

      await panelApi.deleteRepo(doomed.name);
      // In the trash for TRASH_RETENTION (P7D): the objects stay, and so do the keys that read them.
      expect(
        keysOfRepo(await vaultSnapshot(marker.needle), repoId),
        'the objects of the deleted repository wait in its trash',
      ).toHaveLength(stored.length);
      const planned = await querySql(
        `select extract(epoch from shred_after - now())::bigint from repo_storage_key where repo_id = '${repoId}';`,
      );
      expect(planned, 'one data key, to be shredded').toHaveLength(1);
      const sevenDays = 7 * 24 * 3600;
      expect(Number(planned[0]), 'once the trash window (P7D) ends').toBeGreaterThan(
        sevenDays - 600,
      );
      expect(Number(planned[0])).toBeLessThanOrEqual(sevenDays);

      // The window cannot be shorter than a day (TRASH_RETENTION, StorageTrashProperties): it is ended in the
      // database instead. The key task (every 15 s in this stack) then purges and shreds.
      await querySql(
        `update repo_storage_key set shred_after = now() - interval '1 second' where repo_id = '${repoId}';`,
      );
      await expect
        .poll(async () => (await repoKeyRows(repoId)).length, {
          ...POLL,
          message: 'the keys of the deleted repository are shredded',
        })
        .toBe(0);
      expect(
        keysOfRepo(await vaultSnapshot(marker.needle), repoId),
        'its objects, the trash included, are erased from the bucket',
      ).toEqual([]);
      // No wrapped key of the repository is left anywhere: an object of it kept elsewhere (a copy of the bucket)
      // cannot be decrypted any more.
      expect(
        await auditEventsSince('storage-key.shred', since),
        'the shredding is audited',
      ).not.toHaveLength(0);
    });

    test('an encrypted database backup in Repsy Cloud storage restores an empty install', async () => {
      test.setTimeout(900_000);
      const since = new Date();
      const run = await panelPost(`${DATABASE_BACKUPS}/actions/run`);
      expect(run.status, 'the backup is accepted').toBe(202);
      type Backups = {
        enabled?: boolean;
        running?: boolean;
        lastError?: string;
        backups?: { name: string; createdAt: string; keyId: string; currentKey: boolean }[];
      };
      let backup: { name: string; keyId: string; currentKey: boolean } | undefined;
      await expect
        .poll(
          async () => {
            const info = await panelGet<Backups>(DATABASE_BACKUPS);
            backup = info.running
              ? undefined
              : info.backups?.find((candidate) => new Date(candidate.createdAt) >= since);
            return backup !== undefined ? true : (info.lastError ?? 'not stored yet');
          },
          { ...POLL, message: 'the backup is stored' },
        )
        .toBe(true);
      expect(backup?.keyId, 'under the active master key').toBe(masterKeyId(activeKey));
      expect(backup?.currentKey).toBe(true);

      // Only ciphertext leaves the machine: the dump names the repositories, the backup object does not, and it
      // is no pg_dump archive (its files start with PGDMP).
      const named = await vaultSnapshot(rawRepo);
      const backupKey = `${VAULT_PREFIX}backups/${backup?.name ?? ''}`;
      expect(backupKeys(named), 'the backup is in the backups/ prefix of the account').toContain(
        backupKey,
      );
      expect(named.objectsContaining, 'no backup holds a repository name').not.toContain(backupKey);
      expect(
        (await vaultSnapshot('PGDMP')).objectsContaining.filter((key) =>
          backupKeys(named).includes(key),
        ),
        'no backup is a plaintext pg_dump archive',
      ).toEqual([]);

      // The new install: an empty database and a new local disk; the bucket, the link token and the master key
      // are the old ones (README "Restore into an empty installation").
      await emptyDatabase();
      const restored = await recreateRepsyUnwaited({
        files: originalStack,
        env: {
          REPSY_E2E_STORAGE_ENCRYPT_KEY: activeKey,
          REPSY_E2E_STORAGE_ENCRYPT_KEY_PREVIOUS: '',
          REPSY_E2E_BACKUP_RESTORE: 'latest',
        },
        renewVolumes: true,
      });
      expect(restored.state, `Repsy restores the backup and starts${await whyNot(restored)}`).toBe(
        'healthy',
      );
      await relogin();
      expect((await encryptionInfo()).keyId, 'the restored install').toBe(masterKeyId(activeKey));
      expect(
        await auditEventsSince('database-backup.restore', since),
        'the restore is audited',
      ).not.toHaveLength(0);
      await expectEverythingReadable('after the restore into an empty install');

      // README: without REPSY_BACKUP_RESTORE for the next starts.
      await startWithKeys(activeKey);
      await expectEverythingReadable('after the next start of the restored install');
    });

    test('a populated plaintext install migrates to encrypted Repsy Cloud storage and serves from it', async () => {
      test.setTimeout(1_200_000);
      // A plaintext install on the local disk: an empty database and data volume, the encryption off.
      const plaintext = {
        REPSY_E2E_STORAGE_BACKEND: 'file-system',
        REPSY_E2E_STORAGE_ENCRYPTION_ENABLED: 'false',
        REPSY_E2E_STORAGE_ENCRYPT_KEY: '',
        REPSY_E2E_STORAGE_ENCRYPT_KEY_PREVIOUS: '',
      };
      await emptyDatabase();
      const fresh = await recreateRepsyUnwaited({
        files: originalStack,
        env: plaintext,
        renewVolumes: true,
      });
      expect(fresh.state, 'the plaintext install starts').toBe('healthy');
      await relogin();
      expect((await encryptionInfo()).enabled, 'the storage is not encrypted').toBe(false);

      migrationSeeder = new Seeder(panelApi, perTestRunId(env.runId, 36, 2));
      const migrated = [
        await publish(mavenAdapter, RepoType.MAVEN, migrationSeeder),
        await publish(npmAdapter, RepoType.NPM, migrationSeeder),
      ];
      const plainRepo = (await migrationSeeder.createRepo(RepoType.MAVEN, { privateRepo: true }))
        .name;
      const needle = `RPS2984-PLAINTEXT-${migrationSeeder.runId}-${randomBytes(8).toString('hex')}`;
      const plainPath = `io/repsy/e2e/plain-${migrationSeeder.runId}/1.0.0/plain-${migrationSeeder.runId}-1.0.0.jar`;
      const plainContent = `${needle}\n`.repeat(64);
      expect([200, 201], `PUT ${plainPath}`).toContain(
        (await putFile(plainPath, plainContent, plainRepo)).status,
      );

      // Prepare: the plugin's target and the master key; Repsy keeps serving from the local disk.
      const prepared = await recreateRepsyUnwaited({
        files: originalStack,
        env: {
          ...plaintext,
          REPSY_E2E_STORAGE_MIGRATION_TARGET: 'repsy-cloud',
          REPSY_E2E_STORAGE_ENCRYPT_KEY: activeKey,
        },
      });
      expect(prepared.state, 'Repsy starts with the migration target').toBe('healthy');
      await relogin();
      const ready = await panelGet<{
        available?: boolean;
        target?: string;
        unavailableReason?: string;
      }>(STORAGE_MIGRATION);
      expect(ready, 'the migration can run').toMatchObject({
        available: true,
        target: 'repsy-cloud',
      });
      const start = await panelPost(`${STORAGE_MIGRATION}/actions/start`);
      expect(start.status, 'the migration starts').toBe(202);
      type Run = { state?: string; copiedObjects?: number; failedObjects?: number };
      let finished: Run | undefined;
      await expect
        .poll(
          async () => {
            finished = (await panelGet<{ migration?: Run }>(STORAGE_MIGRATION)).migration;
            return finished?.state;
          },
          { timeout: 600_000, intervals: [2_000, 5_000], message: 'the migration completes' },
        )
        .toMatch(/^(COMPLETED|FAILED|STOPPED)$/);
      expect(finished?.state, `the migration completes (${JSON.stringify(finished)})`).toBe(
        'COMPLETED',
      );
      expect(finished?.failedObjects).toBe(0);
      expect(finished?.copiedObjects ?? 0, 'it copied objects').toBeGreaterThan(0);

      // Switch: STORAGE_BACKEND=repsy-cloud, no target. Everything is read from the bucket, decrypted.
      await startWithKeys(activeKey);
      for (const pkg of migrated) {
        await consume(pkg, ADMIN, 'after the migration');
        await consume(pkg, pkg.token, 'after the migration');
      }
      const read = await getFile(plainPath, plainRepo);
      expect(read.status === 200 && read.body === plainContent, 'the raw file reads back').toBe(
        true,
      );

      const snapshot = await vaultSnapshot(needle);
      expect(snapshot.objectsContaining, 'no object holds the plaintext of the raw file').toEqual(
        [],
      );
      const repoIds = [plainRepo, ...migrated.map((pkg) => pkg.world.repoName)];
      for (const name of repoIds) {
        expect(
          keysOfRepo(snapshot, await repoIdOf(name)).length,
          `${name} is in the bucket`,
        ).toBeGreaterThan(0);
      }
      expect(
        snapshot.keys.filter((key) => repoIds.some((name) => key.includes(name))),
        'no stored path carries a repository name',
      ).toEqual([]);
      packages = migrated;
      marker = { needle, content: plainContent, path: plainPath };
      rawRepo = plainRepo;
      await expectEverythingReadable('on the migrated install');
    });
  },
);
