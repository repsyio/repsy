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

import { ComponentFixture, fakeAsync, TestBed, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import {
  PagedModelSbomComponentMatchItem,
  RepoType,
  SbomComponentMatchItem,
  SbomsApi,
  SbomSource,
} from '../../../../generated/api';
import { SecurityComponentsComponent } from './security-components.component';

function matchItem(overrides: Partial<SbomComponentMatchItem> = {}): SbomComponentMatchItem {
  return {
    repoName: 'libs',
    repoType: RepoType.Npm,
    artifactName: 'app',
    artifactVersion: '1.0.0',
    format: 'cyclonedx',
    source: SbomSource.Generated,
    name: 'lodash',
    version: '4.17.21',
    purl: 'pkg:npm/lodash@4.17.21',
    type: 'library',
    ...overrides,
  };
}

function paged(items: SbomComponentMatchItem[], totalPages = 1): PagedModelSbomComponentMatchItem {
  return { content: items, page: { size: 10, number: 0, totalElements: items.length, totalPages } };
}

describe('SecurityComponentsComponent', () => {
  let sbomsApi: jasmine.SpyObj<SbomsApi>;
  let fixture: ComponentFixture<SecurityComponentsComponent>;
  let component: SecurityComponentsComponent;

  beforeEach(() => {
    sbomsApi = jasmine.createSpyObj<SbomsApi>('SbomsApi', ['searchSbomComponents']);
    sbomsApi.searchSbomComponents.and.returnValue(of(paged([matchItem()])) as never);

    TestBed.configureTestingModule({
      imports: [SecurityComponentsComponent],
      providers: [provideRouter([]), { provide: SbomsApi, useValue: sbomsApi }],
    });

    fixture = TestBed.createComponent(SecurityComponentsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  function text(testId: string): string {
    const element = fixture.nativeElement.querySelector(`[data-testid="${testId}"]`) as HTMLElement | null;
    return element?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  }

  it('asks for a component before it searches', () => {
    expect(text('security-components-prompt')).toContain('Type a component name');
    expect(sbomsApi.searchSbomComponents).not.toHaveBeenCalled();
  });

  it('searches once the typing pauses, with the name and the version trimmed', fakeAsync(() => {
    component.onNameSearch(' lod');
    component.onNameSearch(' lodash ');
    component.onVersionSearch(' 4.17.21 ');
    tick(300);
    fixture.detectChanges();

    expect(sbomsApi.searchSbomComponents).toHaveBeenCalledTimes(1);
    expect(sbomsApi.searchSbomComponents.calls.mostRecent().args.slice(0, 4)).toEqual(['4.17.21', 'lodash', 0, 10]);
    expect(text('row-component')).toBe('lodash 4.17.21');
    expect(text('row-purl')).toBe('pkg:npm/lodash@4.17.21');
    expect(text('row-artifact')).toBe('libs / app 1.0.0');
    expect(text('row-meta')).toBe('NPM · Generated SBOM · library');
    expect(text('security-components-count')).toBe('1 match');
  }));

  it('links a row to the SBOM card of its version', fakeAsync(() => {
    component.onNameSearch('lodash');
    tick(300);
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector('[data-testid="row-sbom-link"]') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe('/libs/~/app/1.0.0#sbom');
  }));

  it('leaves a row without a link when its version has no detail page', () => {
    expect(component.matchLink(matchItem({ repoType: RepoType.Maven, artifactName: 'no-group' }))).toBeNull();
  });

  it('says so when nothing matches, and when the search fails', fakeAsync(() => {
    sbomsApi.searchSbomComponents.and.returnValue(of(paged([])) as never);
    component.onNameSearch('nothing');
    tick(300);
    fixture.detectChanges();
    expect(text('security-components-empty')).toBe('No SBOM lists such a component.');

    sbomsApi.searchSbomComponents.and.returnValue(throwError(() => new Error('down')) as never);
    component.onNameSearch('again');
    tick(300);
    fixture.detectChanges();
    expect(text('security-components-empty')).toBe('No SBOM lists such a component.');
  }));

  it('loads another page, and clears the list when the search is emptied', fakeAsync(() => {
    sbomsApi.searchSbomComponents.and.returnValue(of(paged([matchItem()], 3)) as never);
    component.onNameSearch('lodash');
    tick(300);

    component.onPageChange(2);
    expect(sbomsApi.searchSbomComponents.calls.mostRecent().args[2]).toBe(2);

    component.onNameSearch('');
    tick(300);
    fixture.detectChanges();
    expect(component.matches).toEqual([]);
    expect(text('security-components-prompt')).toContain('Type a component name');
  }));
});
