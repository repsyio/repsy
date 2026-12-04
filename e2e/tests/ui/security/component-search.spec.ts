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
 * SBOM-SEARCH (RPS-2818): the component search across repositories, by the real path and without the
 * scanner. A Maven version is deployed with the CycloneDX file the CycloneDX Maven plugin attaches
 * (`<artifactId>-<version>-cyclonedx.json`); the backend keeps it as the version's PUBLISHED SBOM
 * (RPS-2816) and indexes its components, the Security > Components page finds one by the start of its
 * name, narrows it to an exact version, and opens the SBOM card of the version.
 */
import { RepoType } from '../../../src/api/panel-api.js';
import { rawPut } from '../../../src/clients/maven-raw.js';
import { ownerCredential } from '../../../src/clients/raw-http.js';
import {
  SbomSection,
  SecurityComponentsPage,
  SecurityPage,
} from '../../../src/ui/pages/security.js';
import { expect, test } from '../../../src/ui/package-fixtures.js';

test.describe('SBOM-SEARCH the component search', () => {
  test(
    'finds a component of a published SBOM and opens the SBOM card of its version',
    { tag: ['@smoke'] },
    async ({ adminPage, seeder, seedPackage }) => {
      const repo = await seeder.createRepo(RepoType.MAVEN);
      const pkg = await seedPackage(repo);
      const [groupId, artifactId] = pkg.name.split(':');
      const component = `sbom-search-${seeder.runId}`.toLowerCase();
      const sbom = JSON.stringify({
        bomFormat: 'CycloneDX',
        specVersion: '1.6',
        components: [
          {
            type: 'library',
            name: component,
            version: '1.2.3',
            purl: `pkg:npm/${component}@1.2.3`,
          },
          { type: 'library', name: `${component}-other`, version: '2.0.0' },
        ],
      });
      const file = `${groupId.replaceAll('.', '/')}/${artifactId}/${pkg.version}/${artifactId}-${pkg.version}-cyclonedx.json`;

      const put = await rawPut(repo.name, ownerCredential(), file, sbom, 'application/json');
      expect(put.status).toBeLessThan(300);

      const security = new SecurityPage(adminPage);
      await security.goto();
      await adminPage.getByTestId('security-components-link').click();

      const search = new SecurityComponentsPage(adminPage);
      await expect(search.prompt).toBeVisible();
      await search.searchInput.fill(component.toUpperCase());
      await expect(search.rows).toHaveCount(2);

      await search.versionInput.fill('1.2.3');
      await expect(search.rows).toHaveCount(1);
      const row = search.row(component);
      await expect(row.getByTestId('row-purl')).toHaveText(`pkg:npm/${component}@1.2.3`);
      await expect(row.getByTestId('row-artifact')).toHaveText(
        `${repo.name} / ${pkg.name} ${pkg.version}`,
      );
      await expect(row.getByTestId('row-meta')).toContainText('Published SBOM');

      await row.getByTestId('row-sbom-link').click();
      await expect(adminPage).toHaveURL(new RegExp(`/${repo.name}/.+/${pkg.version}#sbom$`));
      await expect(new SbomSection(adminPage).count).toHaveText('2 components');
    },
  );
});
