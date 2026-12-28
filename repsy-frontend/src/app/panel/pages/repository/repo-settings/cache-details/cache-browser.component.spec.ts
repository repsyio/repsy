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

import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { BehaviorSubject, NEVER, of, Subject, throwError } from 'rxjs';

import { CacheApi, RepoPermissionInfo, StorageItemInfo } from '../../../../../../generated/api';
import { MavenService } from '../../maven/services/maven.service';
import { permission } from '../../testing/protocol-service-spec-helpers';
import { CacheBrowserComponent } from './cache-browser.component';

const REPO = 'maven-repo';
const ORG: StorageItemInfo = { name: 'org/', directory: true };
const JAR: StorageItemInfo = { name: 'lib-1.0.jar', directory: false, size: 10 };

describe('CacheBrowserComponent', () => {
  let cacheApi: jasmine.SpyObj<CacheApi>;
  let mavenService: jasmine.SpyObj<MavenService>;
  let repoChanges$: BehaviorSubject<RepoPermissionInfo | null>;

  beforeEach(() => {
    repoChanges$ = new BehaviorSubject<RepoPermissionInfo | null>(permission(REPO, { canManage: true }));
    cacheApi = jasmine.createSpyObj<CacheApi>('CacheApi', ['browseContents']);
    cacheApi.browseContents.and.callFake(((_: string, path: string) => of(path === '/' ? [ORG, JAR] : [JAR])) as never);
    mavenService = jasmine.createSpyObj<MavenService>('MavenService', ['createDownloadToken'], { repoChanges$ });
    mavenService.createDownloadToken.and.returnValue(NEVER);

    TestBed.configureTestingModule({
      imports: [CacheBrowserComponent],
      providers: [
        provideRouter([]),
        { provide: CacheApi, useValue: cacheApi },
        { provide: MavenService, useValue: mavenService },
      ],
    });
  });

  function create() {
    const fixture = TestBed.createComponent(CacheBrowserComponent);
    fixture.detectChanges();
    return { fixture, component: fixture.componentInstance, element: fixture.nativeElement as HTMLElement };
  }

  it('lists the root and walks down and back up', () => {
    const { component } = create();
    expect(component.filteredItems).toEqual([ORG, JAR]);

    component.go(ORG);
    expect(cacheApi.browseContents.calls.mostRecent().args as unknown[]).toEqual([REPO, '/org/']);

    component.goTo(0);
    expect(cacheApi.browseContents.calls.mostRecent().args as unknown[]).toEqual([REPO, '/']);
    expect(component.folders).toEqual([]);
  });

  it('downloads a file under its path in the repository', () => {
    const { component } = create();
    component.go(ORG);
    component.go(JAR);

    expect(mavenService.createDownloadToken).toHaveBeenCalledOnceWith('/org/lib-1.0.jar');
  });

  it('filters by the file name', () => {
    const { component } = create();
    component.search('LIB');

    expect(component.filteredItems).toEqual([JAR]);
  });

  it('tells a folder that cannot be read from an empty one', () => {
    cacheApi.browseContents.and.returnValue(throwError(() => new Error('refused')) as never);
    const { component, element } = create();
    component.search('anything');

    expect(component.filteredItems).toBeNull();
    expect(element.querySelector('[data-testid="cache-browser-not-found"]')).not.toBeNull();
  });

  it('shows the folder asked for last, not the answer that comes last', () => {
    const slow = new Subject<StorageItemInfo[]>();
    const { component } = create();
    cacheApi.browseContents.and.returnValue(slow as never);
    component.go(ORG);
    cacheApi.browseContents.and.returnValue(of([ORG]) as never);
    component.goTo(0);
    slow.next([JAR]);

    expect(component.filteredItems).toEqual([ORG]);
  });

  it('stays in the folder when the permissions of the same repository are loaded again', () => {
    const { component } = create();
    component.go(ORG);
    repoChanges$.next(permission(REPO, { canManage: true }));

    expect(component.folders).toEqual(['org']);
  });
});
