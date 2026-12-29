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

import { CdkDragDrop, DragDropModule, moveItemInArray } from '@angular/cdk/drag-drop';
import { DecimalPipe, NgClass } from '@angular/common';
import { Component, Input, OnInit } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { Observable } from 'rxjs';
import { finalize } from 'rxjs/operators';

import {
  CacheApi,
  CacheStatsInfo,
  ProxiesApi,
  ProxyItem,
  ProxyUpdateForm,
  ReposApi,
} from '../../../../../../generated/api';
import { DangerModalService } from '../../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { ToggleComponent } from '../../../../shared/components/toggle/toggle.component';
import { ByteFormatter } from '../../../../shared/utils/byte-formatter';
import { saveRepoSetting } from '../save-repo-setting';
import { ProxyInfo } from './dtos/proxy-info';

/** The most upstreams the section shows: the largest page of the API. */
const PAGE_SIZE = 100;
const EMPTY_CACHE: CacheStatsInfo = { totalSize: 0, filesCount: 0 };
const URL_PLACEHOLDERS: Record<string, string> = {
  maven: 'https://repo.maven.apache.org/maven2',
  docker: 'https://registry-1.docker.io',
  npm: 'https://registry.npmjs.org',
  cargo: 'https://index.crates.io',
  pypi: 'https://pypi.org',
  golang: 'https://proxy.golang.org',
  helm: 'https://prometheus-community.github.io/helm-charts',
  nuget: 'https://api.nuget.org/v3/index.json',
  ruby: 'https://rubygems.org',
};

/** The upstreams a proxy repository reads missing files from, and the cache of what it read (RPS-2977). */
@Component({
  selector: 'app-proxy',
  templateUrl: './proxy.component.html',
  standalone: true,
  imports: [DecimalPipe, NgClass, ReactiveFormsModule, DragDropModule, ToggleComponent, RouterLink],
})
export class ProxyComponent implements OnInit {
  @Input() repoName: string;
  @Input() repoType: string;

  proxyEnabled = false;
  cacheEnabled = false;
  proxies: ProxyInfo[] = [];
  cacheStats: CacheStatsInfo = EMPTY_CACHE;

  isSaving = false;
  isSubmitting = false;
  isClearingCache = false;

  readonly proxyForm = new FormGroup({
    url: new FormControl({ value: '', disabled: true }, [
      Validators.required,
      Validators.maxLength(2048),
      Validators.pattern(/^https?:\/\/[^\s/$.?#]\S*$/),
    ]),
  });

  constructor(
    private readonly reposApi: ReposApi,
    private readonly proxiesApi: ProxiesApi,
    private readonly cacheApi: CacheApi,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
  ) {}

  ngOnInit(): void {
    this.reposApi.getRepoSettings(this.repoName).subscribe({
      next: (settings) => {
        this.cacheEnabled = settings.cacheEnabled ?? false;
        this.applyProxyEnabled(settings.proxyEnabled ?? false);
        this.loadCacheStats();
      },
      error: () => {},
    });
    this.loadProxies();
  }

  get urlPlaceholder(): string {
    return URL_PLACEHOLDERS[this.repoType] ?? '';
  }

  get cacheSize(): string {
    return ByteFormatter.formatBytes(this.cacheStats.totalSize);
  }

  toggleProxy(): void {
    const isEnabled = this.proxyEnabled;

    this.saveSwitch(this.proxiesApi.updateProxy(this.repoName, { proxyEnabled: isEnabled }), {
      saved: () => {
        this.applyProxyEnabled(isEnabled);
        this.toastService.show(`Proxy ${isEnabled ? 'enabled' : 'disabled'}`, 'success');
      },
      failed: () => (this.proxyEnabled = !isEnabled),
    });
  }

  toggleCache(): void {
    const isEnabled = this.cacheEnabled;

    this.saveSwitch(this.cacheApi.updateCache(this.repoName, { cacheEnabled: isEnabled }), {
      saved: () => {
        this.toastService.show(`Cache ${isEnabled ? 'enabled' : 'disabled'}`, 'success');
        this.loadCacheStats();
      },
      failed: () => (this.cacheEnabled = !isEnabled),
    });
  }

  private saveSwitch(request: Observable<unknown>, outcome: { saved: () => void; failed: () => void }): void {
    this.isSaving = true;
    saveRepoSetting(request, { ...outcome, settled: () => (this.isSaving = false) });
  }

  /** The server switches the cache off with the proxy: there is nothing left to cache. */
  private applyProxyEnabled(isEnabled: boolean): void {
    this.proxyEnabled = isEnabled;

    if (isEnabled) {
      this.proxyForm.enable();
    } else {
      this.proxyForm.disable();
      this.cacheEnabled = false;
    }
  }

  clearCache(): void {
    this.dangerModalService.show('Clear Cache', 'Clear Cache', () => {
      this.isClearingCache = true;
      this.cacheApi
        .clearRepoCache(this.repoName)
        .pipe(finalize(() => (this.isClearingCache = false)))
        .subscribe({
          next: () => {
            this.cacheStats = EMPTY_CACHE;
            this.toastService.show('The cache is being cleared', 'success');
          },
          error: () => {},
        });
    });
  }

  private loadCacheStats(): void {
    if (!this.cacheEnabled) {
      this.cacheStats = EMPTY_CACHE;
      return;
    }

    this.cacheApi.listStats(this.repoName).subscribe({
      next: (stats) => (this.cacheStats = stats),
      error: () => (this.cacheStats = EMPTY_CACHE),
    });
  }

  private loadProxies(): void {
    this.proxiesApi.listProxies(this.repoName, 0, PAGE_SIZE, ['priority,asc']).subscribe({
      next: (page) => (this.proxies = page.content.map((item) => this.toProxyInfo(item))),
      error: () => {},
    });
  }

  createProxy(): void {
    this.proxyForm.markAllAsTouched();

    if (!this.proxyForm.valid || this.isSubmitting) {
      return;
    }

    this.isSubmitting = true;
    this.proxiesApi
      .createProxy(this.repoName, { url: this.proxyForm.value.url, active: true })
      .pipe(finalize(() => (this.isSubmitting = false)))
      .subscribe({
        next: () => {
          this.proxyForm.reset();
          this.toastService.show('Proxy URL added', 'success');
          this.loadProxies();
        },
        error: () => {},
      });
  }

  drop(event: CdkDragDrop<unknown>): void {
    if (event.previousIndex === event.currentIndex) {
      return;
    }

    moveItemInArray(this.proxies, event.previousIndex, event.currentIndex);
    this.proxiesApi
      .updatePriorities(
        this.repoName,
        this.proxies.map((proxy) => proxy.id),
      )
      .subscribe({
        next: () => this.toastService.show('Proxy order updated', 'success'),
        // The order was not saved: show the stored one again.
        error: () => this.loadProxies(),
      });
  }

  deleteProxy(proxyId: string): void {
    this.dangerModalService.show('Delete Proxy URL', 'Delete', () => {
      this.proxiesApi.deleteProxy(this.repoName, proxyId).subscribe({
        next: () => {
          this.proxies = this.proxies.filter((proxy) => proxy.id !== proxyId);
          this.toastService.show('Proxy URL deleted', 'success');
        },
        error: () => {},
      });
    });
  }

  toggleProxyUrl(proxy: ProxyInfo): void {
    const isActive = !proxy.active;

    this.proxiesApi.updateProxyEntry(this.repoName, proxy.id, { active: isActive }).subscribe({
      next: () => {
        proxy.active = isActive;
        this.toastService.show(`Proxy URL ${isActive ? 'enabled' : 'disabled'}`, 'success');
      },
      error: () => {},
    });
  }

  saveAdvancedSettings(proxy: ProxyInfo): void {
    proxy.optionForm.markAllAsTouched();

    if (proxy.optionForm.invalid || proxy.isSaving) {
      return;
    }

    const { password, connectionTimeout, ...options } = proxy.optionForm.value;
    const form: ProxyUpdateForm = { ...options, connectionTimeout: Number(connectionTimeout) };

    // The password is write-only: an empty field keeps the stored one and is not sent.
    if (password?.trim()) {
      form.password = password;
    }

    proxy.isSaving = true;
    this.proxiesApi
      .updateProxyEntry(this.repoName, proxy.id, form)
      .pipe(finalize(() => (proxy.isSaving = false)))
      .subscribe({
        next: (item) => {
          proxy.hasPassword = item.hasPassword;
          proxy.optionForm.get('password')?.reset('');
          this.toastService.show('Advanced settings saved', 'success');
        },
        error: () => {},
      });
  }

  timeoutError(proxy: ProxyInfo): string | null {
    const control = proxy.optionForm.get('connectionTimeout');

    if (!control?.touched || !control.errors) {
      return null;
    }

    return control.errors['required'] ? '• Should not be empty' : '• Should be between 1000 and 60000 ms';
  }

  private toProxyInfo(item: ProxyItem): ProxyInfo {
    const isPrivate = item.privateProxy ?? false;
    const proxy: ProxyInfo = {
      id: item.id,
      url: item.url,
      active: item.active,
      hasPassword: item.hasPassword,
      isSaving: false,
      isPasswordShown: false,
      optionForm: new FormGroup({}),
    };

    // The password rule reads `proxy`, and a control runs its rules while it is built.
    proxy.optionForm = new FormGroup({
      sslValidationDisabled: new FormControl(item.sslValidationDisabled ?? false),
      connectionTimeout: new FormControl(item.connectionTimeout?.toString() ?? '', [
        Validators.required,
        Validators.pattern(/^\d+$/),
        Validators.min(1000),
        Validators.max(60_000),
      ]),
      privateProxy: new FormControl(isPrivate),
      username: new FormControl({ value: item.username ?? '', disabled: !isPrivate }, Validators.required),
      password: new FormControl({ value: '', disabled: !isPrivate }, (control) =>
        proxy.hasPassword ? null : Validators.required(control),
      ),
    });

    proxy.optionForm.get('privateProxy')?.valueChanges.subscribe((isNowPrivate: boolean) => {
      for (const name of ['username', 'password']) {
        const control = proxy.optionForm.get(name);

        if (isNowPrivate) {
          control?.enable();
        } else {
          control?.disable();
        }
      }
    });

    return proxy;
  }
}
