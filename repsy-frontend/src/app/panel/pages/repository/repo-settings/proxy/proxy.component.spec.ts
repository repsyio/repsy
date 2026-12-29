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

import { CdkDragDrop } from '@angular/cdk/drag-drop';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { CacheApi, ProxiesApi, ProxyItem, ReposApi } from '../../../../../../generated/api';
import { DangerModalService } from '../../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { ProxyComponent } from './proxy.component';

const REPO = 'maven-repo';
const CENTRAL: ProxyItem = {
  id: 'p1',
  url: 'https://repo.example.com/maven2',
  active: true,
  hasPassword: false,
  connectionTimeout: 25_000,
};
const PRIVATE: ProxyItem = {
  ...CENTRAL,
  id: 'p2',
  url: 'https://private.example.com',
  privateProxy: true,
  username: 'reader',
  hasPassword: true,
};

describe('ProxyComponent', () => {
  let reposApi: jasmine.SpyObj<ReposApi>;
  let proxiesApi: jasmine.SpyObj<ProxiesApi>;
  let cacheApi: jasmine.SpyObj<CacheApi>;
  let toastService: jasmine.SpyObj<ToastService>;
  const failure = () => throwError(() => new Error('refused')) as never;

  beforeEach(() => {
    reposApi = jasmine.createSpyObj<ReposApi>('ReposApi', ['getRepoSettings']);
    proxiesApi = jasmine.createSpyObj<ProxiesApi>('ProxiesApi', [
      'listProxies',
      'createProxy',
      'updateProxy',
      'updateProxyEntry',
      'updatePriorities',
      'deleteProxy',
    ]);
    cacheApi = jasmine.createSpyObj<CacheApi>('CacheApi', ['updateCache', 'listStats', 'clearRepoCache']);
    toastService = jasmine.createSpyObj<ToastService>('ToastService', ['show']);

    settings(true, true);
    proxiesApi.listProxies.and.returnValue(of({ content: [CENTRAL, PRIVATE], page: {} }) as never);
    for (const call of [
      proxiesApi.createProxy,
      proxiesApi.updateProxy,
      proxiesApi.updatePriorities,
      proxiesApi.deleteProxy,
      cacheApi.updateCache,
      cacheApi.clearRepoCache,
    ]) {
      call.and.returnValue(of(null) as never);
    }
    proxiesApi.updateProxyEntry.and.returnValue(of(PRIVATE) as never);
    cacheApi.listStats.and.returnValue(of({ totalSize: 2048, filesCount: 3 }) as never);

    TestBed.configureTestingModule({
      imports: [ProxyComponent],
      providers: [
        provideRouter([]),
        { provide: ReposApi, useValue: reposApi },
        { provide: ProxiesApi, useValue: proxiesApi },
        { provide: CacheApi, useValue: cacheApi },
        { provide: ToastService, useValue: toastService },
      ],
    });
  });

  function settings(proxyEnabled: boolean, cacheEnabled: boolean): void {
    reposApi.getRepoSettings.and.returnValue(of({ proxyEnabled, cacheEnabled }) as never);
  }

  function create(repoType = 'maven') {
    const fixture = TestBed.createComponent(ProxyComponent);
    fixture.componentInstance.repoName = REPO;
    fixture.componentInstance.repoType = repoType;
    fixture.detectChanges();
    const element = fixture.nativeElement as HTMLElement;
    const find = (id: string) => element.querySelector<HTMLElement>(`[data-testid="${id}"]`);
    return { component: fixture.componentInstance, element, find };
  }

  const confirm = () => TestBed.inject(DangerModalService).call();

  it('shows the upstreams and what the cache holds', () => {
    const { element, find } = create();

    expect(element.querySelectorAll('[data-testid="proxy-row"]')).toHaveSize(2);
    expect(find('proxy-cache-files').textContent).toContain('3');
    expect(find('proxy-cache-storage').textContent).toContain('2');
  });

  for (const [repoType, url] of [
    ['npm', 'https://registry.npmjs.org'],
    ['cargo', 'https://index.crates.io'],
    ['pypi', 'https://pypi.org'],
    ['golang', 'https://proxy.golang.org'],
    ['helm', 'https://prometheus-community.github.io/helm-charts'],
    ['nuget', 'https://api.nuget.org/v3/index.json'],
    ['ruby', 'https://rubygems.org'],
  ]) {
    it(`names the ${repoType} registry and says that a published package is not mixed`, () => {
      const { component, find } = create(repoType);

      expect(component.urlPlaceholder).toBe(url);
      expect(find('proxy-own-package-hint')).not.toBeNull();
      expect(find('proxy-docker-hint')).toBeNull();
      expect(find('proxy-cache-browse')).toBeNull();
    });
  }

  it('says that an OCI chart of a Helm upstream is only listed', () => {
    expect(create('helm').find('proxy-helm-hint')).not.toBeNull();
    expect(create('npm').find('proxy-helm-hint')).toBeNull();
  });

  it('explains the namespace of a Docker upstream, whose cache has no names to browse', () => {
    const docker = create('docker');
    const maven = create();

    expect(docker.component.urlPlaceholder).toBe('https://registry-1.docker.io');
    expect(docker.find('proxy-docker-hint')).not.toBeNull();
    expect(docker.find('proxy-cache-browse')).toBeNull();
    expect(maven.component.urlPlaceholder).toContain('maven');
    expect(maven.find('proxy-docker-hint')).toBeNull();
    expect(maven.find('proxy-cache-browse')).not.toBeNull();
  });

  it('asks for no cache numbers while the cache is off', () => {
    settings(true, false);
    const { find } = create();

    expect(cacheApi.listStats).not.toHaveBeenCalled();
    expect(find('proxy-cache-clear')).toBeNull();
  });

  it('switches the cache off with the proxy', () => {
    const { component } = create();
    component.proxyEnabled = false;
    component.toggleProxy();

    expect(proxiesApi.updateProxy).toHaveBeenCalledOnceWith(REPO, { proxyEnabled: false });
    expect(component.cacheEnabled).toBeFalse();
    expect(component.proxyForm.disabled).toBeTrue();
  });

  it('puts a switch back when it was not saved', () => {
    proxiesApi.updateProxy.and.returnValue(failure());
    cacheApi.updateCache.and.returnValue(failure());
    const { component } = create();

    component.proxyEnabled = false;
    component.toggleProxy();
    component.cacheEnabled = false;
    component.toggleCache();

    expect(component.proxyEnabled).toBeTrue();
    expect(component.cacheEnabled).toBeTrue();
    expect(component.isSaving).toBeFalse();
  });

  it('adds an upstream and loads the list again', () => {
    const { component } = create();
    component.proxyForm.setValue({ url: 'https://other.example.com' });
    component.createProxy();

    expect(proxiesApi.createProxy).toHaveBeenCalledOnceWith(REPO, { url: 'https://other.example.com', active: true });
    expect(proxiesApi.listProxies).toHaveBeenCalledTimes(2);
  });

  it('sends no URL that is not http or https', () => {
    const { component } = create();
    component.proxyForm.setValue({ url: 'ftp://other.example.com' });
    component.createProxy();

    expect(proxiesApi.createProxy).not.toHaveBeenCalled();
  });

  it('saves the order after a drag, and shows the stored one when that fails', () => {
    const { component } = create();
    const drag = { previousIndex: 1, currentIndex: 0 } as CdkDragDrop<unknown>;
    component.drop(drag);

    expect(proxiesApi.updatePriorities).toHaveBeenCalledOnceWith(REPO, ['p2', 'p1']);

    proxiesApi.updatePriorities.and.returnValue(failure());
    component.drop(drag);

    expect(component.proxies.map((proxy) => proxy.id)).toEqual(['p1', 'p2']);
  });

  it('switches one upstream off', () => {
    const { component, find } = create();
    find('proxy-active-toggle').click();

    expect(proxiesApi.updateProxyEntry).toHaveBeenCalledOnceWith(REPO, 'p1', { active: false });
    expect(component.proxies[0].active).toBeFalse();
  });

  it('removes an upstream only after the confirmation', () => {
    const { component, find } = create();
    find('proxy-delete').click();
    expect(proxiesApi.deleteProxy).not.toHaveBeenCalled();
    confirm();

    expect(proxiesApi.deleteProxy).toHaveBeenCalledOnceWith(REPO, 'p1');
    expect(component.proxies.map((proxy) => proxy.id)).toEqual(['p2']);
  });

  it('clears the cache only after the confirmation', () => {
    const { component, find } = create();
    find('proxy-cache-clear').click();
    expect(cacheApi.clearRepoCache).not.toHaveBeenCalled();
    confirm();

    expect(component.cacheStats.filesCount).toBe(0);
  });

  it('keeps the stored password when the field is left empty', () => {
    const { component } = create();
    component.saveAdvancedSettings(component.proxies[1]);

    expect(proxiesApi.updateProxyEntry).toHaveBeenCalledOnceWith(REPO, 'p2', {
      sslValidationDisabled: false,
      connectionTimeout: 25_000,
      privateProxy: true,
      username: 'reader',
    });
  });

  it('needs a username and a password once an upstream becomes private', () => {
    const { component } = create();
    const proxy = component.proxies[0];
    proxy.optionForm.get('privateProxy').setValue(true);
    component.saveAdvancedSettings(proxy);
    expect(proxiesApi.updateProxyEntry).not.toHaveBeenCalled();

    proxy.optionForm.patchValue({ username: 'u', password: 'secret' });
    component.saveAdvancedSettings(proxy);

    expect(proxiesApi.updateProxyEntry.calls.mostRecent().args[2]).toEqual(
      jasmine.objectContaining({ username: 'u', password: 'secret', privateProxy: true }),
    );
  });

  it('says what is wrong with a timeout', () => {
    const { component } = create();
    const proxy = component.proxies[0];
    expect(component.timeoutError(proxy)).toBeNull();

    proxy.optionForm.patchValue({ connectionTimeout: '5' });
    component.saveAdvancedSettings(proxy);
    expect(component.timeoutError(proxy)).toContain('between 1000 and 60000');

    proxy.optionForm.patchValue({ connectionTimeout: '' });
    expect(component.timeoutError(proxy)).toContain('not be empty');
  });
});
