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
 * RPS-2799, RPS-2802: the retention policy routes (`/api/repos/{repoName}/retention-policy`, all 7 operations)
 * against a running stack. Each response is checked against `openapi-spec.yaml` (`src/api/spec-contract.ts`).
 * The run test seeds versions over raw HTTP, previews the rules, asks for a run and waits for the scheduler
 * (the e2e stack polls every 5 seconds, `RETENTION_INTERVAL` in docker-compose.stack.yml), then checks that the
 * run deleted exactly what the preview listed and that the package keeps the rest. Repsy Cloud has no retention
 * routes until RPS-2804, hence `@cloud-skip`.
 */
import {
  callOperation,
  expectBare,
  expectCovers,
  expectFailure,
} from '../../src/api/contract-checks.js';
import { RepoType } from '../../src/api/panel-api.js';
import { ERROR_CODES } from '../../src/error-codes.js';
import { expect, test } from '../../src/scenarios/fixtures.js';
import { seedPackage } from '../../src/seed/packages.js';

/** Every operation of the retention routes this spec calls; a route the spec gains must be added. */
const EXERCISED = [
  'getRetentionPolicy',
  'updateRetentionPolicy',
  'updateRetentionPolicyStatus',
  'runRetentionPolicy',
  'previewRetentionPolicy',
  'listRetentionRuns',
  'listRetentionRunVersions',
];

/** How long a requested run may take to be picked up and finish on the e2e stack. */
const RUN_TIMEOUT_MS = 90_000;

interface PolicyItem {
  enabled: boolean;
  nextRunAt?: string;
  lastRunAt?: string;
}

interface PreviewInfo {
  versionCount: number;
  totalBytes: number;
  versions: { packageName: string; version: string }[];
}

interface RunItem {
  id: string;
  manual: boolean;
  status: 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED';
  deletedVersions: number;
  failedVersions: number;
  freedBytes: number;
}

const enable = async (repoName: string, enabled: boolean): Promise<PolicyItem> =>
  expectBare(
    'updateRetentionPolicyStatus',
    await callOperation('updateRetentionPolicyStatus', { repoName }, { body: { enabled } }),
  ) as PolicyItem;

/**
 * The newest manual run of the repo once it has finished. A scheduled run may come first: enabling makes the policy
 * due at once, so the scheduler can run it with the rules of that moment.
 */
async function awaitFinishedRun(repoName: string): Promise<RunItem> {
  let finished: RunItem | undefined;
  await expect
    .poll(
      async () => {
        const page = expectBare(
          'listRetentionRuns',
          await callOperation('listRetentionRuns', { repoName }),
        ) as { content: RunItem[] };
        finished = page.content.find((run) => run.manual && run.status !== 'RUNNING');
        return finished?.status;
      },
      { timeout: RUN_TIMEOUT_MS, message: 'a finished manual retention run' },
    )
    .toBeDefined();
  return finished as RunItem;
}

test.describe('Retention policy panel API', { tag: ['@cloud-skip'] }, () => {
  test('the spec exercises every retention operation', () => {
    expectCovers(EXERCISED, '/api/repos/{repoName}/retention-policy');
  });

  test('a policy starts disabled, changes only once enabled, and refuses Docker', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const repoName = repo.name;
    const rules = {
      cadence: 'DAILY',
      packageRegex: 'e2e-.*',
      keepVersionRegex: '.*-lts',
      keepLastN: 3,
      keepDays: 14,
      prereleaseOnly: true,
    };

    const initial = expectBare(
      'getRetentionPolicy',
      await callOperation('getRetentionPolicy', { repoName }),
    ) as PolicyItem;
    expect(initial.enabled, 'a new policy is disabled').toBe(false);
    expect(initial.nextRunAt, 'a disabled policy has no next run').toBeUndefined();

    expectFailure(
      'updateRetentionPolicy',
      await callOperation('updateRetentionPolicy', { repoName }, { body: rules }),
      400,
      ERROR_CODES.RETENTION_POLICY_DISABLED,
    );
    expectFailure(
      'runRetentionPolicy',
      await callOperation('runRetentionPolicy', { repoName }),
      400,
      ERROR_CODES.RETENTION_POLICY_DISABLED,
    );

    const enabled = await enable(repoName, true);
    expect(enabled.enabled).toBe(true);
    expect(enabled.nextRunAt, 'enabling makes the policy due').toBeDefined();

    expect(
      expectBare(
        'updateRetentionPolicy',
        await callOperation('updateRetentionPolicy', { repoName }, { body: rules }),
      ),
    ).toMatchObject({ enabled: true, ...rules });
    expect(
      expectBare('getRetentionPolicy', await callOperation('getRetentionPolicy', { repoName })),
      'the read answers what the update stored',
    ).toMatchObject(rules);

    expectFailure(
      'updateRetentionPolicy',
      await callOperation(
        'updateRetentionPolicy',
        { repoName },
        { body: { ...rules, keepLastN: 0 } },
      ),
      400,
      ERROR_CODES.VALIDATION_ERROR,
    );

    const disabled = await enable(repoName, false);
    expect(disabled.nextRunAt, 'disabling clears the next run').toBeUndefined();

    const docker = await seeder.createRepo(RepoType.DOCKER);
    expectFailure(
      'getRetentionPolicy',
      await callOperation('getRetentionPolicy', { repoName: docker.name }),
      400,
      ERROR_CODES.RETENTION_POLICY_UNSUPPORTED,
    );
    expectFailure(
      'getRetentionPolicy',
      await callOperation('getRetentionPolicy', { repoName: 'e2e-no-such-repo' }),
      404,
      ERROR_CODES.REPO_NOT_FOUND,
    );
    expectFailure(
      'getRetentionPolicy',
      await callOperation('getRetentionPolicy', { repoName }, { anonymous: true }),
      401,
      ERROR_CODES.LOGIN_REQUIRED,
    );
    expectFailure(
      'listRetentionRunVersions',
      await callOperation('listRetentionRunVersions', {
        repoName,
        runId: '00000000-0000-7000-8000-000000000000',
      }),
      404,
      ERROR_CODES.ITEM_NOT_FOUND,
    );
  });

  test('a run deletes what the preview listed and the package keeps the rest', async ({
    seeder,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const repoName = repo.name;
    const packageName = `e2e-${seeder.runId}-retained`;
    // Published in this order, so each is newer than the one before.
    for (const version of ['1.0.0', '1.0.1', '1.0.2', '1.0.3', '1.0.4']) {
      await seedPackage(repo, seeder, { name: packageName, version, scoped: false });
    }
    // Keep the two newest and 1.0.0 by pattern; age does not matter (keepDays 0).
    const rules = {
      cadence: 'WEEKLY',
      packageRegex: '.*',
      keepVersionRegex: '1\\.0\\.0',
      keepLastN: 2,
      keepDays: 0,
      prereleaseOnly: false,
    };

    const preview = expectBare(
      'previewRetentionPolicy',
      await callOperation('previewRetentionPolicy', { repoName }, { body: rules }),
    ) as PreviewInfo;
    expect(preview.versions.map((v) => `${v.packageName}@${v.version}`)).toEqual([
      `${packageName}@1.0.1`,
      `${packageName}@1.0.2`,
    ]);
    expect(preview.versionCount).toBe(2);

    await enable(repoName, true);
    expectBare(
      'updateRetentionPolicy',
      await callOperation('updateRetentionPolicy', { repoName }, { body: rules }),
    );
    const accepted = await callOperation('runRetentionPolicy', { repoName });
    expect(accepted.status, `runRetentionPolicy: ${accepted.text.slice(0, 300)}`).toBe(202);
    expect(accepted.headers.get('location'), 'Location is the list of runs').toContain(
      `/api/repos/${encodeURIComponent(repoName)}/retention-policy/runs`,
    );

    const run = await awaitFinishedRun(repoName);
    expect(run).toMatchObject({ status: 'SUCCEEDED', deletedVersions: 2, failedVersions: 0 });
    expect(run.freedBytes, 'the deleted tarballs freed space').toBeGreaterThan(0);

    const deleted = expectBare(
      'listRetentionRunVersions',
      await callOperation('listRetentionRunVersions', { repoName, runId: run.id }),
    ) as { content: { packageName: string; version: string }[] };
    expect(deleted.content.map((v) => v.version)).toEqual(['1.0.1', '1.0.2']);

    const remaining = expectBare(
      'listNpmPackageVersions',
      await callOperation(
        'listNpmPackageVersions',
        { repoName, packageName },
        { query: 'size=100' },
      ),
    ) as { content: { version: string }[] };
    expect(remaining.content.map((v) => v.version).sort()).toEqual(['1.0.0', '1.0.3', '1.0.4']);

    // The policy is not due again until its cadence has passed, so the next pass deletes nothing more.
    const after = expectBare(
      'getRetentionPolicy',
      await callOperation('getRetentionPolicy', { repoName }),
    ) as PolicyItem;
    expect(after.lastRunAt, 'the run is recorded on the policy').toBeDefined();
  });
});
