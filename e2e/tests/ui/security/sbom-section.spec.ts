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
 * SBOM-UI (RPS-2817): the SBOM card of a version's detail page (`<app-sbom-section>`), against
 * stubbed SBOM and scan endpoints on a real version page (a package seeded over raw HTTP). It covers
 * what the scanner stub cannot make on demand: several SBOMs of one version, filters over many
 * components, and every state without an SBOM. The real path is `security-real/sbom.spec.ts`.
 */
import { readFile } from 'node:fs/promises';

import { RepoType } from '../../../src/api/panel-api.js';
import { DESCRIPTORS, protocolPages } from '../../../src/ui/pages/protocol.js';
import { SbomSection, ScanSection } from '../../../src/ui/pages/security.js';
import { expect, test } from '../../../src/ui/security-fixtures.js';
import {
  SbomSource,
  ScanScript,
  ScanStatus,
  sbomComponent,
  sbomItem,
  stubSupportedRepoTypes,
  stubVersionSboms,
  stubVersionScans,
  type SbomState,
} from '../../../src/ui/security-stubs.js';
import { SECURITY_CASES } from './cases.js';

const MOCKED = '@mocked';
const ALL_TYPES = SECURITY_CASES.map(({ type }) => type);
const DOCUMENT = '{"bomFormat":"CycloneDX","specVersion":"1.6","components":[]}';

function readyState(): SbomState {
  return {
    sboms: [sbomItem({ componentCount: 12 })],
    components: [
      sbomComponent('lodash', { findingCount: 2, licenses: ['MIT'] }),
      sbomComponent('left-pad', { licenses: ['WTFPL'] }),
      ...Array.from({ length: 10 }, (_, i) =>
        sbomComponent(`dep-${i}`, { licenses: ['Apache-2.0'] }),
      ),
    ],
    document: DOCUMENT,
  };
}

test.describe('SBOM-UI the SBOM card of a version', { tag: MOCKED }, () => {
  for (const { protocol, type } of SECURITY_CASES) {
    test(`${protocol}: the card sits below the scan section and downloads the document`, async ({
      adminPage,
      seeder,
      seedPackage,
    }) => {
      const repo = await seeder.createRepo(type);
      const pkg = await seedPackage(repo);
      const detail = protocolPages(adminPage, DESCRIPTORS[protocol], repo.name).detail(pkg);
      await stubSupportedRepoTypes(adminPage, ALL_TYPES);
      await stubVersionScans(
        adminPage,
        repo.name,
        new ScanScript({ status: ScanStatus.COMPLETED }),
        type,
      );
      await stubVersionSboms(adminPage, repo.name, readyState());
      const card = new SbomSection(adminPage);

      await detail.goto();

      await expect(card.format).toHaveText('CycloneDX 1.6');
      await expect(card.count).toHaveText('12 components');
      const scanBox = await new ScanSection(adminPage).root.boundingBox();
      const cardBox = await card.root.boundingBox();
      expect(cardBox!.y, 'the card is below the scan section').toBeGreaterThan(scanBox!.y);

      // The download works while the card is closed.
      const download = adminPage.waitForEvent('download');
      await card.download.click();
      const file = await download;
      expect(file.suggestedFilename()).toBe('sbom.cdx.json');
      expect(await readFile(await file.path(), 'utf8')).toBe(DOCUMENT);
    });
  }

  test('the components are paged and filtered, and a component with findings leads to the scan section', async ({
    adminPage,
    seeder,
    seedPackage,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const pkg = await seedPackage(repo);
    const detail = protocolPages(adminPage, DESCRIPTORS.npm, repo.name).detail(pkg);
    await stubSupportedRepoTypes(adminPage, ALL_TYPES);
    await stubVersionScans(adminPage, repo.name, new ScanScript({ status: ScanStatus.COMPLETED }));
    await stubVersionSboms(adminPage, repo.name, readyState());
    const card = new SbomSection(adminPage);

    await detail.goto();
    await card.expand();

    await expect(card.meta).toContainText('Made by the scan of');
    await expect(card.meta).toContainText('2 K');
    await expect(card.rows).toHaveCount(10);
    await card.pagination.next.click();
    await expect(card.rows).toHaveCount(2);

    await card.queryFilter.fill('pkg:npm/left');
    await expect(card.rows).toHaveCount(1);
    await expect(card.rows.first()).toContainText('left-pad');

    await card.queryFilter.fill('');
    await card.licenseFilter.fill('mit');
    await expect(card.rows).toHaveCount(1);
    await expect(card.rows.first()).toContainText('lodash');

    await card.licenseFilter.fill('GPL-3.0');
    await expect(card.noMatch).toBeVisible();

    await card.licenseFilter.fill('MIT');
    await card.findingsLink.click();
    await expect(adminPage).toHaveURL(/#security$/);
  });

  test('a version with a publisher SBOM and a scanner one opens on the publisher one and switches', async ({
    adminPage,
    seeder,
    seedPackage,
  }) => {
    const repo = await seeder.createRepo(RepoType.MAVEN);
    const pkg = await seedPackage(repo);
    const detail = protocolPages(adminPage, DESCRIPTORS.maven, repo.name).detail(pkg);
    const state = readyState();
    state.sboms = [
      sbomItem({ source: SbomSource.GENERATED }),
      sbomItem({ source: SbomSource.PUBLISHED }),
      sbomItem({ format: 'spdx', specVersion: '2.3', source: SbomSource.PUBLISHED }),
    ];
    await stubSupportedRepoTypes(adminPage, ALL_TYPES);
    await stubVersionScans(
      adminPage,
      repo.name,
      new ScanScript({ status: ScanStatus.COMPLETED }),
      RepoType.MAVEN,
    );
    const sboms = await stubVersionSboms(adminPage, repo.name, state);
    const card = new SbomSection(adminPage);

    await detail.goto();
    await card.expand();

    await expect(card.meta).toContainText('Shipped by the publisher');
    await card.choice('spdx', SbomSource.PUBLISHED).click();
    await expect(card.format).toHaveText('SPDX 2.3');
    await expect
      .poll(() => sboms.components.last()?.pathname ?? '')
      .toMatch(/\/sboms\/spdx\/components$/);
  });

  test('without an SBOM the card says why: not scanned, running, failed, or none kept', async ({
    adminPage,
    seeder,
    seedPackage,
  }) => {
    const repo = await seeder.createRepo(RepoType.PYPI);
    const pkg = await seedPackage(repo);
    const detail = protocolPages(adminPage, DESCRIPTORS.pypi, repo.name).detail(pkg);
    const empty: SbomState = { sboms: [], components: [], document: '' };
    await stubSupportedRepoTypes(adminPage, ALL_TYPES);
    await stubVersionSboms(adminPage, repo.name, empty);
    const card = new SbomSection(adminPage);

    // Never scanned: "Scan Now", which starts a scan and waits for it.
    const script = new ScanScript();
    const handle = await stubVersionScans(adminPage, repo.name, script, RepoType.PYPI);
    await detail.goto();
    await card.expand();
    await expect(card.notMade).toBeVisible();
    await card.scanNowButton.click();
    await expect(card.running).toBeVisible();
    expect(handle.script.calls.trigger).toBe(1);

    for (const [status, shown] of [
      [ScanStatus.FAILED, card.failed],
      [ScanStatus.COMPLETED, card.missing],
    ] as const) {
      await stubVersionScans(adminPage, repo.name, new ScanScript({ status }), RepoType.PYPI);
      await adminPage.reload();
      await detail.expectLoaded();
      await card.expand();
      await expect(shown).toBeVisible();
      await expect(card.rescanButton).toBeVisible();
    }

    // A type without a scanner and without an SBOM has no card at all.
    await stubSupportedRepoTypes(adminPage, []);
    await adminPage.reload();
    await detail.expectLoaded();
    await expect(card.root).toHaveCount(0);
  });
});
