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

import { CommonModule } from '@angular/common';
import { Component, DestroyRef, inject, OnInit } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { debounceTime, distinctUntilChanged, finalize, Subject } from 'rxjs';

import { PagedModelSbomComponentMatchItem, SbomComponentMatchItem, SbomsApi } from '../../../../generated/api';
import { SpinnerComponent } from '../../../shared/components/spinner/spinner.component';
import { PaginationComponent } from '../../shared/components/pagination/pagination.component';
import { SearchboxComponent } from '../../shared/components/searchbox/searchbox.component';
import { ArtifactDetailRoute, buildArtifactDetailRoute } from '../../shared/utils/security-detail-route.utils';

const SEARCH_DEBOUNCE_MS = 300;

interface ComponentQuery {
  q: string;
  componentVersion: string;
}

/**
 * The component search across the SBOMs of every repository (RPS-2818): which versions ship a component, by the
 * start of its name or purl and, optionally, one exact version of it. A row opens the SBOM card of the version.
 */
@Component({
  selector: 'app-security-components',
  standalone: true,
  imports: [CommonModule, RouterLink, SpinnerComponent, PaginationComponent, SearchboxComponent],
  templateUrl: './security-components.component.html',
})
export class SecurityComponentsComponent implements OnInit {
  isLoading = false;
  matches: SbomComponentMatchItem[] = [];
  pagedData: PagedModelSbomComponentMatchItem = {
    content: [],
    page: { size: 0, number: 0, totalElements: 0, totalPages: 0 },
  };
  pageNum = 0;
  readonly pageSize = 10;
  query: ComponentQuery = { q: '', componentVersion: '' };

  private readonly sbomsApi = inject(SbomsApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly query$ = new Subject<ComponentQuery>();
  /** What the two boxes hold now, ahead of the debounced `query` the list was loaded for. */
  private typed: ComponentQuery = { q: '', componentVersion: '' };
  private readonly links = new WeakMap<SbomComponentMatchItem, ArtifactDetailRoute | null>();

  get hasQuery(): boolean {
    return this.query.q.trim() !== '' || this.query.componentVersion.trim() !== '';
  }

  ngOnInit(): void {
    this.query$
      .pipe(
        debounceTime(SEARCH_DEBOUNCE_MS),
        distinctUntilChanged((a, b) => a.q === b.q && a.componentVersion === b.componentVersion),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe((query) => {
        this.query = query;
        this.pageNum = 0;
        this.loadMatches();
      });
  }

  onNameSearch(q: string): void {
    this.typed = { ...this.typed, q };
    this.query$.next(this.typed);
  }

  onVersionSearch(componentVersion: string): void {
    this.typed = { ...this.typed, componentVersion };
    this.query$.next(this.typed);
  }

  onPageChange(pageNum: number): void {
    this.pageNum = pageNum;
    this.loadMatches();
  }

  /** The detail page of the match's version, built once per row (the template binds its `queryParams` object). */
  matchLink(match: SbomComponentMatchItem): ArtifactDetailRoute | null {
    let link = this.links.get(match);
    if (link === undefined) {
      link = buildArtifactDetailRoute(match.repoType, match.repoName, match.artifactName, match.artifactVersion);
      this.links.set(match, link);
    }
    return link;
  }

  private loadMatches(): void {
    if (!this.hasQuery) {
      this.matches = [];
      this.pagedData = { content: [], page: { size: 0, number: 0, totalElements: 0, totalPages: 0 } };
      return;
    }

    this.isLoading = true;

    this.sbomsApi
      .searchSbomComponents(
        this.query.componentVersion.trim() || undefined,
        this.query.q.trim() || undefined,
        this.pageNum,
        this.pageSize,
      )
      .pipe(finalize(() => (this.isLoading = false)))
      .subscribe({
        next: (paged) => {
          this.pagedData = paged;
          this.matches = paged.content ?? [];
        },
        error: () => {
          this.matches = [];
        },
      });
  }
}
