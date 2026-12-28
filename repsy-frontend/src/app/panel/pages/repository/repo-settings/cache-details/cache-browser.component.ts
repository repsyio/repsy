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

import { DatePipe, NgClass, NgOptimizedImage } from '@angular/common';
import { Component, OnDestroy } from '@angular/core';
import { RouterLink } from '@angular/router';
import { of, Subject, Subscription } from 'rxjs';
import { catchError, distinctUntilChanged, filter, map, switchMap } from 'rxjs/operators';

import { environment } from '../../../../../../environments/environment';
import { CacheApi, StorageItemInfo } from '../../../../../../generated/api';
import { SpinnerComponent } from '../../../../../shared/components/spinner/spinner.component';
import { EmptyListComponent } from '../../../../shared/components/empty-list/empty-list.component';
import { SearchboxComponent } from '../../../../shared/components/searchbox/searchbox.component';
import { ByteFormatter } from '../../../../shared/utils/byte-formatter';
import { MavenService } from '../../maven/services/maven.service';

/** The files a proxy repository keeps of its upstreams, one folder at a time (RPS-2977). */
@Component({
  selector: 'app-cache-browser',
  standalone: true,
  imports: [DatePipe, NgClass, NgOptimizedImage, RouterLink, SearchboxComponent, SpinnerComponent, EmptyListComponent],
  templateUrl: './cache-browser.component.html',
})
export class CacheBrowserComponent implements OnDestroy {
  loading = false;
  repoName = '';
  folders: string[] = [];
  searchText = '';

  /** Null while the folder cannot be read, which is not the same as an empty folder. */
  filteredItems: StorageItemInfo[] | null = [];

  private items: StorageItemInfo[] | null = [];
  private readonly folderRequests$ = new Subject<string>();
  private readonly subscriptions = new Subscription();

  constructor(
    private readonly mavenService: MavenService,
    private readonly cacheApi: CacheApi,
  ) {
    this.subscriptions.add(
      this.folderRequests$
        .pipe(
          // Only the folder asked for last is shown, however late an earlier answer comes.
          switchMap((path) => this.cacheApi.browseContents(this.repoName, path).pipe(catchError(() => of(null)))),
        )
        .subscribe((items: StorageItemInfo[] | null) => {
          this.items = items;
          this.filteredItems = items;
          this.loading = false;
        }),
    );
    this.subscriptions.add(
      this.mavenService.repoChanges$
        .pipe(
          filter((repo) => !!repo),
          map((repo) => repo.repoName ?? ''),
          distinctUntilChanged(),
        )
        .subscribe((repoName) => {
          this.repoName = repoName;
          this.goTo(0);
        }),
    );
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
  }

  search(fileName: string): void {
    this.searchText = fileName;
    this.filteredItems =
      this.items?.filter((item) => item.name.toLocaleLowerCase().includes(fileName.toLocaleLowerCase())) ?? null;
  }

  go(item: StorageItemInfo): void {
    if (!item.directory) {
      this.download(this.path + item.name);
      return;
    }

    this.folders = [...this.folders, item.name.replace(/\/$/, '')];
    this.loadFolder();
  }

  /** Back to the first `depth` folders of the path; 0 is the root. */
  goTo(depth: number): void {
    this.folders = this.folders.slice(0, depth);
    this.loadFolder();
  }

  formatBytes(bytes: number): string {
    return ByteFormatter.formatBytes(bytes);
  }

  private get path(): string {
    return '/' + this.folders.map((folder) => folder + '/').join('');
  }

  private loadFolder(): void {
    this.loading = true;
    this.searchText = '';
    this.folderRequests$.next(this.path);
  }

  /** The repository serves a cached file under its own path; the token opens only that path, for a minute. */
  private download(path: string): void {
    this.mavenService.createDownloadToken(path).subscribe({
      next: (downloadToken) => {
        location.href = `${environment.repoBaseUrl}/${this.repoName}${path}?downloadToken=${encodeURIComponent(downloadToken)}`;
      },
      error: () => {},
    });
  }
}
