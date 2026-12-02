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
 * What the version-policy specs of the package formats share (RPS-2785, `tests/<protocol>/version-policy.spec.ts`):
 * a `World` for one coordinate published as the admin, and the two outcomes of a real client's upload under a
 * policy. A refused upload is 403 (the adapter's raw companion request gets the same answer as the client), the
 * client exits non-zero and the package is exactly as it was; an accepted one is stored and the real client of the
 * format consumes the very bytes that were published.
 */
import { expect } from '@playwright/test';

import { adminCredential } from '../clients/raw-http.js';
import type { ProtocolAdapter } from './adapter.js';
import type { World } from './world.js';

/**
 * A world that publishes and consumes `packageName@version` in `repoName` as the admin. `redeploy` marks a
 * publish of a version that exists already (`Scenario.reuseCoordinates`), so npm is given `--force` past its own
 * client-side refusal and the request reaches the server.
 */
export function policyWorld(
  protocol: string,
  repoName: string,
  packageName: string,
  version: string,
  options: { redeploy?: boolean } = {},
): World {
  const coordinates = { packageName, version };
  return {
    scenario: {
      id: 'version-policy',
      tags: [],
      repo: { privateRepo: true },
      credential: 'admin-password',
      ...(options.redeploy ? { reuseCoordinates: true } : {}),
      expect: { publish: 'ok', consume: 'ok' },
    },
    protocol,
    repoName,
    credential: adminCredential(),
    publishTarget: coordinates,
    consumeTarget: coordinates,
  };
}

/** The real client's upload of `world` is refused with 403 and leaves the package as it was. */
export async function expectPublishRefusedByPolicy<F>(
  adapter: ProtocolAdapter<F>,
  world: World,
): Promise<void> {
  const before = await adapter.fingerprint(world);
  const published = await adapter.publish(world);
  const what = `${adapter.client.name} ${adapter.client.publishVerb} ${world.publishTarget.version}`;
  expect(published.httpStatus, `${what}: the policy refuses it`).toBe(403);
  expect(published.clientExitCode, `${what}: the client fails (${published.command})`).not.toBe(0);
  await adapter.expectNothingStored(world, before);
}

/** The real client's upload of `world` is accepted, and the real client consumes exactly what was uploaded. */
export async function expectPublishStored<F>(
  adapter: ProtocolAdapter<F>,
  world: World,
): Promise<void> {
  const what = `${adapter.client.name} ${adapter.client.publishVerb} ${world.publishTarget.version}`;
  const published = await adapter.publish(world);
  expect(published.httpStatus, `${what}: accepted`).toBeLessThan(300);
  expect(published.clientExitCode, `${what}: the client succeeds (${published.command})`).toBe(0);

  const resolved = await adapter.resolve(world);
  expect(resolved.clientExitCode, `${adapter.client.consumeVerb}: ${resolved.command}`).toBe(0);
  expect(resolved.contentSha256, 'the consumer gets the uploaded content').toBe(
    published.contentSha256,
  );
}
