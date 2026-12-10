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

import { HttpHeaders, HttpResponse } from '@angular/common/http';
import { SimpleChange } from '@angular/core';
import { fakeAsync, tick } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';

import { environment } from '../../../../../environments/environment';
import {
  SbomComponentItem,
  SbomItem,
  SbomsApi,
  SbomSource,
  ScanStatus,
  SecurityScansApi,
  VulnerabilityScanInfo,
} from '../../../../../generated/api';
import { SecurityScanSupportService } from '../../services/security-scan-support.service';
import { ToastService } from '../toast/toast.service';
import { preferredSbom, SbomSectionComponent } from './sbom-section.component';

const REPO = 'acme-repo';
const ARTIFACT = 'acme-artifact';
const VERSION = '1.0.0';
const POLL_INTERVAL_MS = 3000;

const reply = (data: unknown): never => of(data) as never;

function sbom(format: string, source: SbomSource, extra: Partial<SbomItem> = {}): SbomItem {
  return {
    format,
    source,
    specVersion: format === 'spdx' ? '2.3' : '1.6',
    componentCount: 2,
    sizeBytes: 2048,
    sha256: 'a'.repeat(64),
    createdAt: '2026-12-04T10:00:00Z',
    ...extra,
  };
}

function componentItem(name: string, findingCount = 0): SbomComponentItem {
  return { name, licenses: ['MIT'], findingCount };
}

describe('SbomSectionComponent', () => {
  let component: SbomSectionComponent;
  let sbomsApi: jasmine.SpyObj<SbomsApi>;
  let scansApi: jasmine.SpyObj<SecurityScansApi>;
  let supportService: jasmine.SpyObj<SecurityScanSupportService>;
  let toastService: jasmine.SpyObj<ToastService>;

  let sboms: SbomItem[];
  let scans: VulnerabilityScanInfo[];

  beforeEach(() => {
    sboms = [sbom('cyclonedx', SbomSource.Generated, { scanId: 'scan-1' })];
    scans = [];

    sbomsApi = jasmine.createSpyObj<SbomsApi>('SbomsApi', [
      'listSboms',
      'listScopedSboms',
      'listSbomComponents',
      'listScopedSbomComponents',
      'downloadSbom',
      'downloadScopedSbom',
    ]);
    sbomsApi.listSboms.and.callFake(() => reply(sboms));
    sbomsApi.listScopedSboms.and.callFake(() => reply(sboms));
    sbomsApi.listSbomComponents.and.returnValue(
      reply({
        content: [componentItem('lodash', 2), componentItem('left-pad')],
        page: { totalPages: 3, totalElements: 22 },
      }),
    );
    sbomsApi.listScopedSbomComponents.and.returnValue(
      reply({ content: [componentItem('a')], page: { totalPages: 1 } }),
    );

    scansApi = jasmine.createSpyObj<SecurityScansApi>('SecurityScansApi', [
      'listVulnerabilityScans',
      'listScopedVulnerabilityScans',
      'triggerVulnerabilityScan',
      'triggerScopedVulnerabilityScan',
    ]);
    scansApi.listVulnerabilityScans.and.callFake(() => reply({ content: scans }));
    scansApi.listScopedVulnerabilityScans.and.callFake(() => reply({ content: scans }));
    scansApi.triggerVulnerabilityScan.and.returnValue(reply(undefined));
    scansApi.triggerScopedVulnerabilityScan.and.returnValue(reply(undefined));

    supportService = jasmine.createSpyObj<SecurityScanSupportService>('SecurityScanSupportService', ['isSupported']);
    supportService.isSupported.and.returnValue(of(true));
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);

    component = new SbomSectionComponent(sbomsApi, scansApi, supportService, toastService);
    component.repoType = 'MAVEN';
    component.repoName = REPO;
    component.artifactName = ARTIFACT;
    component.artifactVersion = VERSION;
    component.ngOnInit();
  });

  afterEach(() => component.ngOnDestroy());

  function bind(): void {
    component.ngOnChanges({ artifactVersion: new SimpleChange(null, VERSION, true) });
  }

  it('links to the SBOM page of the docs', () => {
    expect(component.docsUrl).toBe(`${environment.docsBase}/getting-started/software-bill-of-materials/`);
  });

  describe('the SBOM of the version', () => {
    it('is ready with the SBOM the card prefers, and loads components only when expanded', () => {
      sboms = [sbom('cyclonedx', SbomSource.Generated), sbom('cyclonedx', SbomSource.Published)];

      bind();

      expect(component.state).toBe('ready');
      expect(component.selected?.source).toBe(SbomSource.Published);
      expect(component.formatLabel(component.selected!)).toBe('CycloneDX 1.6');
      expect(component.sizeLabel(component.selected!)).toBe('2 K');
      expect(component.isPublished(component.selected!)).toBeTrue();
      expect(sbomsApi.listSbomComponents).not.toHaveBeenCalled();

      component.toggleExpanded();

      expect(sbomsApi.listSbomComponents).toHaveBeenCalledWith(
        ARTIFACT,
        VERSION,
        'cyclonedx',
        REPO,
        SbomSource.Published,
        undefined,
        undefined,
        0,
        10,
      );
      expect(component.components).toHaveSize(2);
      expect(component.componentsTotalPages).toBe(3);
      expect(component.componentsTotalCount).toBe(22);
    });

    it('does nothing until the coordinates are all known', () => {
      component.artifactVersion = '';

      bind();

      expect(sbomsApi.listSboms).not.toHaveBeenCalled();
      expect(component.state).toBe('loading');
    });

    it('loads the components again when it is expanded while ready', () => {
      component.expanded = true;

      bind();

      expect(sbomsApi.listSbomComponents).toHaveBeenCalledTimes(1);
    });

    it('reads a scoped npm package through the scoped routes', () => {
      component.artifactName = '@acme/widget';

      bind();
      component.toggleExpanded();

      expect(sbomsApi.listScopedSboms).toHaveBeenCalledWith('acme', 'widget', VERSION, REPO);
      expect(sbomsApi.listScopedSbomComponents).toHaveBeenCalled();
      expect(component.components).toHaveSize(1);
    });

    it('is hidden when the list cannot be read', () => {
      sbomsApi.listSboms.and.returnValue(throwError(() => new Error('down')));

      bind();

      expect(component.state).toBe('hidden');
    });
  });

  describe('filters and pages', () => {
    beforeEach(() => {
      bind();
      component.toggleExpanded();
      sbomsApi.listSbomComponents.calls.reset();
    });

    it('filters by name or purl and by licence after a pause, from the first page', fakeAsync(() => {
      component.componentsPageNum = 2;

      component.onQuery(' lod ');
      component.onLicense('MIT');
      tick(300);

      expect(sbomsApi.listSbomComponents).toHaveBeenCalledOnceWith(
        ARTIFACT,
        VERSION,
        'cyclonedx',
        REPO,
        SbomSource.Generated,
        'MIT',
        'lod',
        0,
        10,
      );
    }));

    it('loads the page asked for', () => {
      component.loadComponentsPage(2);

      expect(sbomsApi.listSbomComponents.calls.mostRecent().args[7]).toBe(2);
    });

    it('switches to another SBOM of the version', () => {
      const spdx = sbom('spdx', SbomSource.Published);

      component.select(spdx);

      expect(component.selected).toBe(spdx);
      expect(sbomsApi.listSbomComponents.calls.mostRecent().args[2]).toBe('spdx');
    });

    it('keeps the components it has when collapsed and expanded again', () => {
      component.toggleExpanded();
      component.toggleExpanded();

      expect(sbomsApi.listSbomComponents).not.toHaveBeenCalled();
    });
  });

  describe('without an SBOM', () => {
    beforeEach(() => {
      sboms = [];
    });

    it('is hidden when the format is not scanned', () => {
      supportService.isSupported.and.returnValue(of(false));
      component.ngOnInit();

      bind();

      expect(component.state).toBe('hidden');
      expect(scansApi.listVulnerabilityScans).not.toHaveBeenCalled();
    });

    it('waits for the list of scanned types when it comes after the SBOM list', () => {
      const supported$ = new Subject<boolean>();
      supportService.isSupported.and.returnValue(supported$);

      bind();

      expect(component.state).toBe('loading');
      supported$.next(true);
      expect(component.state).toBe('notMade');
    });

    it('is not made yet when the version was never scanned', () => {
      bind();

      expect(component.state).toBe('notMade');
      expect(scansApi.listVulnerabilityScans).toHaveBeenCalledWith(ARTIFACT, VERSION, REPO, 0, 1, ['createdAt,desc']);
    });

    it('says the last scan failed', () => {
      scans = [{ id: 's', status: ScanStatus.Failed }];

      bind();

      expect(component.state).toBe('failed');
    });

    it('says the completed scan kept no SBOM', () => {
      scans = [{ id: 's', status: ScanStatus.Completed }];

      bind();

      expect(component.state).toBe('missing');
    });

    it('is hidden when the scans cannot be read', () => {
      scansApi.listVulnerabilityScans.and.returnValue(throwError(() => new Error('down')));

      bind();

      expect(component.state).toBe('hidden');
    });

    it('waits for a running scan and then shows its SBOM', fakeAsync(() => {
      scans = [{ id: 's', status: ScanStatus.Running }];

      bind();
      tick(0);

      expect(component.state).toBe('running');

      scans = [{ id: 's', status: ScanStatus.Completed }];
      sboms = [sbom('cyclonedx', SbomSource.Generated)];
      tick(POLL_INTERVAL_MS);

      expect(component.state).toBe('ready');
      component.ngOnDestroy();
    }));

    it('starts a scan and waits for it', fakeAsync(() => {
      bind();

      component.triggerScan();

      expect(scansApi.triggerVulnerabilityScan).toHaveBeenCalledWith(ARTIFACT, VERSION, REPO);
      expect(toastService.show).toHaveBeenCalledWith('Vulnerability scan triggered', 'success');
      expect(component.state).toBe('running');
      expect(component.triggering).toBeFalse();
      component.ngOnDestroy();
    }));

    it('starts the scan of a scoped npm package through the scoped route', fakeAsync(() => {
      component.artifactName = '@acme/widget';
      bind();

      component.triggerScan();

      expect(scansApi.triggerScopedVulnerabilityScan).toHaveBeenCalledWith('acme', 'widget', VERSION, REPO);
      expect(scansApi.listScopedVulnerabilityScans).toHaveBeenCalled();
      component.ngOnDestroy();
    }));

    it('stays as it was when the scan cannot be started', () => {
      scansApi.triggerVulnerabilityScan.and.returnValue(throwError(() => new Error('denied')));
      bind();

      component.triggerScan();

      expect(component.state).toBe('notMade');
      expect(component.triggering).toBeFalse();
    });
  });

  describe('download', () => {
    function respond(headers: Record<string, string>): void {
      const response = new HttpResponse({ body: new Blob(['{}']), headers: new HttpHeaders(headers) });
      sbomsApi.downloadSbom.and.returnValue(reply(response));
      sbomsApi.downloadScopedSbom.and.returnValue(reply(response));
    }

    beforeEach(() => {
      spyOn(URL, 'createObjectURL').and.returnValue('blob:sbom');
      spyOn(URL, 'revokeObjectURL');
    });

    it('saves the document under the name the server gives', () => {
      const click = spyOn(HTMLAnchorElement.prototype, 'click');
      respond({ 'Content-Disposition': 'attachment; filename="acme-artifact-1.0.0.cdx.json"' });
      bind();

      component.download(new Event('click'));

      expect(sbomsApi.downloadSbom.calls.mostRecent().args as unknown[]).toEqual([
        ARTIFACT,
        VERSION,
        'cyclonedx',
        REPO,
        SbomSource.Generated,
        'response',
        false,
        { httpHeaderAccept: 'application/json' },
      ]);
      expect((click.calls.mostRecent().object as HTMLAnchorElement).download).toBe('acme-artifact-1.0.0.cdx.json');
      expect(component.downloading).toBeFalse();
    });

    it('names the file itself when the server gives no name', () => {
      const click = spyOn(HTMLAnchorElement.prototype, 'click');
      respond({});
      sboms = [sbom('spdx', SbomSource.Published)];
      component.artifactName = '@acme/widget';
      bind();

      component.download();

      expect(sbomsApi.downloadScopedSbom).toHaveBeenCalled();
      expect((click.calls.mostRecent().object as HTMLAnchorElement).download).toBe('acme-widget-1.0.0.spdx.json');
    });

    it('does nothing without an SBOM', () => {
      component.download();

      expect(sbomsApi.downloadSbom).not.toHaveBeenCalled();
    });

    it('lets the error interceptor report a failed download', () => {
      sbomsApi.downloadSbom.and.returnValue(throwError(() => new Error('gone')));
      bind();

      component.download();

      expect(component.downloading).toBeFalse();
    });
  });

  describe('preferredSbom', () => {
    it('takes the publisher CycloneDX, then the scanner one, then SPDX', () => {
      const spdx = sbom('spdx', SbomSource.Published);
      const generated = sbom('cyclonedx', SbomSource.Generated);
      const published = sbom('cyclonedx', SbomSource.Published);

      expect(preferredSbom([spdx, generated, published])).toBe(published);
      expect(preferredSbom([spdx, generated])).toBe(generated);
      expect(preferredSbom([spdx])).toBe(spdx);
    });
  });
});
