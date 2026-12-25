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
 * Building blocks of the encrypted storage leg (RPS-2954, `tests/stack/encrypted-storage.spec.ts`, README.md
 * "Encrypted storage leg"): the raw bucket behind Repsy (MinIO, read through the `minio-mc` service of
 * docker-compose.stack-encrypted.yml), the stub of Repsy Cloud's credentials endpoint (`cloud-stub`), and a
 * recreate of the Repsy container that may NOT come up (a wrong or missing master key). Like `stack.ts`, they
 * only touch containers of the compose project `REPSY_E2E_STACK_PROJECT`, and only the stack runner (which has
 * the Docker socket) calls them.
 */
import { createHmac } from 'node:crypto';

import { run } from './exec.js';
import { currentComposeFiles, findRepsyContainer, type ComposeFiles } from './stack.js';

const STACK_PROJECT = process.env.REPSY_E2E_STACK_PROJECT || 'repsy-e2e';

/** The bucket and the account prefix of docker-compose.stack-encrypted.yml. */
export const VAULT_BUCKET = 'repsy-vault';
export const VAULT_PREFIX = 'e2e-account/';

/** The master key the stack was started with (run.sh, e2e/.encrypted/<project>/master-key). */
export function stackMasterKey(): string {
  const key = process.env.REPSY_E2E_STORAGE_ENCRYPT_KEY ?? '';
  if (key === '') {
    throw new Error(
      'REPSY_E2E_STORAGE_ENCRYPT_KEY is empty: start the stack with ./run.sh local up --encrypted and run the ' +
        'tests with REPSY_E2E_ENCRYPTED=1',
    );
  }
  return key;
}

/**
 * The id Repsy gives a master key (`RecoveryFileUtils.keyIdOf`): `mk-` and the first 8 bytes, in hex, of an
 * HMAC-SHA-256 of a fixed label under the key. Lets a spec tell which key is active without reading it back.
 */
export function masterKeyId(base64Key: string): string {
  const mac = createHmac('sha256', Buffer.from(base64Key, 'base64'))
    .update('repsy/storage/master-key-id')
    .digest();
  return `mk-${mac.subarray(0, 8).toString('hex')}`;
}

async function docker(
  args: readonly string[],
  label: string,
  timeoutMs = 120_000,
  input?: string,
): Promise<string> {
  const result = await run('docker', args, {
    cwd: '/tmp',
    label,
    timeoutMs,
    ...(input !== undefined ? { input } : {}),
  });
  if (result.exitCode !== 0) {
    throw new Error(`${result.command} failed (exit ${result.exitCode}): ${result.stderr.trim()}`);
  }
  return result.stdout.trim();
}

/** The container of the service `service` of the stack, running or not. */
export async function findServiceContainer(service: string): Promise<string> {
  const out = await docker(
    [
      'ps',
      '--all',
      '--quiet',
      '--filter',
      `label=com.docker.compose.project=${STACK_PROJECT}`,
      '--filter',
      `label=com.docker.compose.service=${service}`,
    ],
    'docker-ps-service',
  );
  const ids = out.split('\n').filter((line) => line.trim() !== '');
  if (ids.length !== 1) {
    throw new Error(
      `Expected one "${service}" container of the compose project "${STACK_PROJECT}", found ${ids.length}. ` +
        'Start the stack with ./run.sh local up --encrypted first.',
    );
  }
  return ids[0];
}

/** What the raw bucket holds: every object key (below the bucket) and the objects that contain `needle`. */
export interface VaultSnapshot {
  keys: string[];
  objectsContaining: string[];
}

/**
 * Copies the whole bucket out of MinIO (as its root user, past any account key) inside the `minio-mc`
 * container and reports its object keys and the objects whose bytes contain `needle`. The copy is removed
 * afterwards; nothing leaves the container but names.
 */
export async function vaultSnapshot(needle: string): Promise<VaultSnapshot> {
  const mc = await findServiceContainer('minio-mc');
  const script = [
    'set -eu',
    'rm -rf /tmp/vault-copy',
    `mc mirror --quiet vault/${VAULT_BUCKET} /tmp/vault-copy > /dev/null`,
    'cd /tmp/vault-copy',
    'find . -type f | sed "s|^\\./||" | sort',
    'echo "--- containing"',
    'grep -rlF -- "$NEEDLE" . | sed "s|^\\./||" || true',
    'rm -rf /tmp/vault-copy',
  ].join('\n');
  const out = await docker(['exec', '-e', `NEEDLE=${needle}`, mc, 'sh', '-c', script], 'mc-mirror');
  const [keyPart, containingPart = ''] = out.split('--- containing');
  const lines = (text: string) =>
    text
      .split('\n')
      .map((line) => line.trim())
      .filter((line) => line !== '');
  return { keys: lines(keyPart ?? ''), objectsContaining: lines(containingPart) };
}

/** Switches the credentials stub: `ro` answers the read-only key (`readOnly: true`), `rw` the read-write one. */
export async function setCloudKeyMode(mode: 'rw' | 'ro'): Promise<void> {
  const stub = await findServiceContainer('cloud-stub');
  await docker(['exec', stub, 'sh', '-c', `echo ${mode} > /tmp/stub-mode`], 'stub-mode');
}

/** Makes "Repsy Cloud" unreachable (the stub container stopped) or reachable again (started, healthy). */
export async function setCloudReachable(reachable: boolean): Promise<void> {
  const stub = await findServiceContainer('cloud-stub');
  if (!reachable) {
    await docker(['stop', '--time', '1', stub], 'stub-stop');
    return;
  }
  await docker(['start', stub], 'stub-start');
  const deadline = Date.now() + 60_000;
  while (Date.now() < deadline) {
    const health = await docker(
      ['inspect', '--format', '{{.State.Health.Status}}', stub],
      'stub-health',
    );
    if (health === 'healthy') {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000));
  }
  throw new Error('the credentials stub is not healthy 60 s after its start');
}

export interface UnwaitedRecreateOptions {
  /** Variables the stack files interpolate, for this recreate only (the master keys). */
  env: Record<string, string>;
  /** A fresh `/app/data` volume: the local disk of the installation is lost (its key file with it). */
  renewVolumes?: boolean;
  files?: ComposeFiles;
}

/** How a recreated Repsy container ended up: healthy, or exited (with its log). */
export interface RecreateOutcome {
  container: string;
  state: 'healthy' | 'exited';
  exitCode: number;
}

/**
 * Recreates the Repsy container with `env` WITHOUT `--wait`, and waits until it is healthy or has exited: the
 * start of a Repsy whose master key is missing or wrong fails, which `recreateRepsy` of `stack.ts` (compose
 * `--wait`) would turn into an error before the spec could read why.
 */
export async function recreateRepsyUnwaited(
  options: UnwaitedRecreateOptions,
): Promise<RecreateOutcome> {
  const base = options.files ?? (await currentComposeFiles());
  const args = [
    'compose',
    '-p',
    STACK_PROJECT,
    '--project-directory',
    base.workingDir,
    ...base.files.flatMap((file) => ['-f', file]),
    'up',
    '--detach',
    '--no-deps',
    '--no-build',
    '--force-recreate',
    ...(options.renewVolumes ? ['--renew-anon-volumes'] : []),
    'repsy',
  ];
  const result = await run('docker', args, {
    cwd: '/tmp',
    env: options.env,
    extendEnv: true,
    timeoutMs: 180_000,
    label: 'docker-compose-recreate-unwaited',
  });
  if (result.exitCode !== 0) {
    throw new Error(`${result.command} failed (exit ${result.exitCode}): ${result.stderr.trim()}`);
  }
  const container = await findServiceContainer('repsy');
  return waitHealthyOrExited(container);
}

/** Polls the container until its healthcheck says healthy or the process has exited (at most 4 minutes). */
export async function waitHealthyOrExited(container: string): Promise<RecreateOutcome> {
  const deadline = Date.now() + 240_000;
  let last = '';
  while (Date.now() < deadline) {
    const out = await docker(
      [
        'inspect',
        '--format',
        '{{.State.Status}}|{{.State.ExitCode}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}',
        container,
      ],
      'docker-inspect-outcome',
    );
    last = out;
    const [status, exitCode, health] = out.split('|');
    if (status === 'exited' || status === 'dead') {
      return { container, state: 'exited', exitCode: Number(exitCode) };
    }
    if (health === 'healthy') {
      return { container, state: 'healthy', exitCode: 0 };
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000));
  }
  throw new Error(
    `Repsy container ${container} is neither healthy nor exited after 4 minutes: ${last}`,
  );
}

/** `docker start` of a stopped Repsy container, waited until healthy or exited. */
export async function startRepsy(container: string): Promise<RecreateOutcome> {
  await docker(['start', container], 'docker-start');
  return waitHealthyOrExited(container);
}

/**
 * Writes `content` to `path` inside the volumes of the STOPPED container `container`, as the image's runtime
 * user, owner-only (mode 0600 in a 0700 directory, as Repsy keeps its key file): what an operator does when
 * they copy a recovery file into place. A throwaway container of the same image mounts the volumes; the
 * content goes through stdin, so it is in no command line and no error message.
 */
export async function writeOwnerOnlyFile(
  container: string,
  path: string,
  content: string,
): Promise<void> {
  const image = await docker(
    ['inspect', '--format', '{{.Config.Image}}', container],
    'docker-inspect-image',
  );
  const dir = path.substring(0, path.lastIndexOf('/'));
  const script = [
    'set -eu',
    `mkdir -p "${dir}"`,
    `cat > "${path}"`,
    `chown -R appuser:appgroup "${dir}"`,
    `chmod 700 "${dir}"`,
    `chmod 600 "${path}"`,
  ].join('\n');
  await docker(
    [
      'run',
      '--rm',
      '--interactive',
      '--volumes-from',
      container,
      '--user',
      'root',
      '--entrypoint',
      'sh',
      image,
      '-c',
      script,
    ],
    'docker-run-write-file',
    120_000,
    content,
  );
}

/** The Repsy container of the stack right now (running). */
export async function repsyContainer(): Promise<string> {
  return findRepsyContainer();
}

/** The keys of `snapshot` that belong to the repository `repoId`: `<prefix><type>/<repo id>/...` (RPS-2984). */
export function keysOfRepo(snapshot: VaultSnapshot, repoId: string): string[] {
  return snapshot.keys.filter((key) => key.slice(VAULT_PREFIX.length).split('/')[1] === repoId);
}

/** The database backups in the bucket: `<prefix>backups/repsy-db-<time>-<master key id>.<dialect>.rbk` (RPS-2974). */
export function backupKeys(snapshot: VaultSnapshot): string[] {
  return snapshot.keys.filter((key) => key.startsWith(`${VAULT_PREFIX}backups/`));
}

/** The `master-key` and `checksum` lines of a recovery file (`RecoveryFileUtils.format`). */
export function parseRecoveryFile(content: string): { masterKey: string; checksum: string } {
  const field = (name: string): string => {
    const line = content.split('\n').find((candidate) => candidate.startsWith(`${name}:`));
    if (line === undefined) {
      throw new Error(`the recovery file has no "${name}" line`);
    }
    return line.slice(name.length + 1).trim();
  };
  return { masterKey: field('master-key'), checksum: field('checksum') };
}

/**
 * Runs `sql` in the stack's PostgreSQL database as its owner (docker-compose.stack.yml) and returns the rows,
 * one line each, the columns separated by `|`. The SQL goes through stdin. For what the API does not show: the
 * wrapped repository keys of a deleted repository and the end of its trash window (RPS-2984).
 */
export async function querySql(sql: string): Promise<string[]> {
  const postgres = await findServiceContainer('postgres');
  const out = await docker(
    [
      'exec',
      '--interactive',
      postgres,
      'psql',
      '--username',
      'repsy',
      '--dbname',
      'repsy',
      '--no-psqlrc',
      '--set',
      'ON_ERROR_STOP=1',
      '--tuples-only',
      '--no-align',
    ],
    'psql',
    60_000,
    sql,
  );
  return out.split('\n').filter((line) => line.trim() !== '');
}

/** Stops the Repsy container (a clean stop) and returns it. */
export async function stopRepsy(): Promise<string> {
  const repsy = await findServiceContainer('repsy');
  await docker(['stop', '--time', '120', repsy], 'docker-stop-repsy', 180_000);
  return repsy;
}

/**
 * The database of a new install: stops Repsy, then drops the stack's database and creates it again empty. The
 * bucket is left as it is; the next start of Repsy (with `renewVolumes`, for a lost local disk too) is a new
 * install on the old storage.
 */
export async function emptyDatabase(): Promise<void> {
  await stopRepsy();
  const postgres = await findServiceContainer('postgres');
  await docker(
    [
      'exec',
      postgres,
      'psql',
      '--username',
      'repsy',
      '--dbname',
      'postgres',
      '--no-psqlrc',
      '--set',
      'ON_ERROR_STOP=1',
      '--command',
      'DROP DATABASE IF EXISTS repsy WITH (FORCE)',
      '--command',
      'CREATE DATABASE repsy OWNER repsy',
    ],
    'psql-empty-database',
  );
}
