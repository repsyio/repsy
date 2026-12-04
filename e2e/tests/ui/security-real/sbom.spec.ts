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
 * SBOM-01 (`@scanner`, RPS-2817): the SBOM the scanner makes reaches the panel by the REAL path. The
 * stub scanner answers a `vuln-critical` package with three findings and a CycloneDX document with one
 * component per finding; the backend stores the document with the scan (RPS-2814), and the version
 * page's SBOM card lists those components, filters them, marks the ones with findings and downloads
 * the very document. Runs only against a stack started with `./run.sh local up --scanner` and
 * `REPSY_UI_OPT_IN=scanner`, like SEC-01.
 */
import { readFile } from 'node:fs/promises';

import { RepoType } from '../../../src/api/panel-api.js';
import { DESCRIPTORS, protocolPages } from '../../../src/ui/pages/protocol.js';
import { SbomSection } from '../../../src/ui/pages/security.js';
import {
  SCANNER_TAG,
  expect,
  newestFinishedScan,
  scanPackageName,
  skipUnlessScannerOptedIn,
  test,
} from '../../../src/ui/scanner-fixtures.js';

test.describe('SBOM-01 the SBOM of a scanned version', { tag: SCANNER_TAG }, () => {
  skipUnlessScannerOptedIn();
  test.describe.configure({ timeout: 120_000 });

  test('npm: the card shows, filters and downloads the SBOM the scan made', async ({
    adminPage,
    seeder,
    seedPackage,
    panelApi,
  }) => {
    const repo = await seeder.createRepo(RepoType.NPM);
    const pkg = await seedPackage(repo, {
      name: scanPackageName('npm', seeder.runId, 'vuln-critical'),
    });
    await newestFinishedScan(panelApi, repo.name, pkg);
    const detail = protocolPages(adminPage, DESCRIPTORS.npm, repo.name).detail(pkg);
    const card = new SbomSection(adminPage);

    await detail.goto();

    await expect(card.format).toHaveText('CycloneDX 1.6');
    await expect(card.count).toHaveText('3 components');
    await card.expand();
    await expect(card.meta).toContainText('Made by the scan of');
    await expect(card.rows).toHaveCount(3);
    // Every component is a package a finding names, so each one carries the warning link.
    await expect(card.findingsLink).toHaveCount(3);

    await card.queryFilter.fill('stub-lib-high');
    await expect(card.rows).toHaveCount(1);

    const download = adminPage.waitForEvent('download');
    await card.download.click();
    const file = await download;
    expect(file.suggestedFilename()).toMatch(/\.cdx\.json$/);
    const document = JSON.parse(await readFile(await file.path(), 'utf8')) as {
      bomFormat: string;
      components: unknown[];
    };
    expect(document.bomFormat).toBe('CycloneDX');
    expect(document.components).toHaveLength(3);
  });
});
