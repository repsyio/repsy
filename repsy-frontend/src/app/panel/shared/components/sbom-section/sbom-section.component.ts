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
import { HttpResponse } from '@angular/common/http';
import { Component, Input, OnChanges, OnDestroy, OnInit, SimpleChanges } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Observable, of, Subject, Subscription } from 'rxjs';
import { debounceTime, finalize, map, switchMap, take } from 'rxjs/operators';

import { environment } from '../../../../../environments/environment';
import {
  PagedModelSbomComponentItem,
  PagedModelVulnerabilityScanInfo,
  SbomComponentItem,
  SbomItem,
  SbomsApi,
  SbomSource,
  ScanStatus,
  SecurityScansApi,
  VulnerabilityScanInfo,
} from '../../../../../generated/api';
import { SpinnerComponent } from '../../../../shared/components/spinner/spinner.component';
import { SecurityScanSupportService } from '../../services/security-scan-support.service';
import { ByteFormatter } from '../../utils/byte-formatter';
import { pollUntilTerminal } from '../../utils/poll-until-terminal.utils';
import { saveBlob } from '../../utils/save-blob.utils';
import { splitScopedArtifactName } from '../../utils/scoped-artifact.utils';
import { CopyClipboardComponent } from '../copy-clipboard/copy-clipboard.component';
import { PaginationComponent } from '../pagination/pagination.component';
import { ToastService } from '../toast/toast.service';
import { TooltipComponent } from '../tooltip/tooltip.component';

const COMPONENTS_PAGE_SIZE = 10;
const FILTER_DEBOUNCE_MS = 300;
const POLL_INTERVAL_MS = 3000;
const CYCLONEDX = 'cyclonedx';
const ACTIVE_STATUSES: ReadonlySet<ScanStatus> = new Set([ScanStatus.Pending, ScanStatus.Queued, ScanStatus.Running]);
const FORMAT_LABELS: Readonly<Record<string, string>> = { cyclonedx: 'CycloneDX', spdx: 'SPDX' };
const FILE_SUFFIXES: Readonly<Record<string, string>> = { cyclonedx: '.cdx.json', spdx: '.spdx.json' };
const FILE_NAME_PATTERN = /filename="?([^";]+)"?/;

/**
 * What the card shows: the SBOM, or why there is none. {@code notMade}: the version was never
 * scanned; {@code running}: a scan is on its way; {@code failed}: the last scan failed;
 * {@code missing}: the last scan completed without an SBOM (scanned before SBOMs were kept, or the
 * SBOM was over the scanner's size limit); {@code hidden}: no SBOM and no scanning for the format.
 */
export type SbomState = 'loading' | 'ready' | 'notMade' | 'running' | 'failed' | 'missing' | 'hidden';

/**
 * The download asks for the document as application/json. Download-manager browser extensions take
 * over a response of the SBOM media type, and the request then never ends, which leaves the button
 * on "Downloading..." (RPS-2857).
 */
const DOWNLOAD_OPTIONS = { httpHeaderAccept: 'application/json' } as const;

/**
 * The SBOM of a version (RPS-2817): a collapsible card below the Security section with the format,
 * the component count, a download, and the paged components with a name or purl filter and a
 * licence filter. A component with findings links to the Security section.
 */
@Component({
  selector: 'app-sbom-section',
  standalone: true,
  imports: [CommonModule, RouterLink, SpinnerComponent, PaginationComponent, CopyClipboardComponent, TooltipComponent],
  templateUrl: './sbom-section.component.html',
})
export class SbomSectionComponent implements OnInit, OnChanges, OnDestroy {
  @Input({ required: true }) repoType: string;
  @Input({ required: true }) repoName: string;
  @Input({ required: true }) artifactName: string;
  @Input({ required: true }) artifactVersion: string;
  @Input() canTriggerScan = false;

  state: SbomState = 'loading';
  expanded = false;
  triggering = false;
  downloading = false;
  sboms: SbomItem[] = [];
  selected: SbomItem | null = null;

  components: SbomComponentItem[] = [];
  loadingComponents = false;
  componentsPageNum = 0;
  componentsTotalPages = 0;
  componentsTotalCount = 0;
  query = '';
  license = '';

  private filterSub: Subscription | null = null;
  private pollingSub: Subscription | null = null;
  /** The SBOM page of the docs, which the question-mark link of the card opens (RPS-2822). */
  readonly docsUrl = `${environment.docsBase}/getting-started/software-bill-of-materials/`;

  private readonly filterChanges$ = new Subject<void>();

  constructor(
    private readonly sbomsApi: SbomsApi,
    private readonly securityScansApi: SecurityScansApi,
    private readonly securityScanSupportService: SecurityScanSupportService,
    private readonly toastService: ToastService,
  ) {}

  ngOnInit(): void {
    this.filterSub = this.filterChanges$.pipe(debounceTime(FILTER_DEBOUNCE_MS)).subscribe(() => {
      this.componentsPageNum = 0;
      this.loadComponents();
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    const coordinatesChanged = changes['repoName'] || changes['artifactName'] || changes['artifactVersion'];

    if (coordinatesChanged && this.repoName && this.artifactName && this.artifactVersion) {
      this.refresh();
    }
  }

  ngOnDestroy(): void {
    this.filterSub?.unsubscribe();
    this.stopPolling();
  }

  toggleExpanded(): void {
    this.expanded = !this.expanded;

    if (this.expanded && this.state === 'ready' && !this.components.length && !this.loadingComponents) {
      this.loadComponents();
    }
  }

  select(sbom: SbomItem): void {
    this.selected = sbom;
    this.componentsPageNum = 0;
    this.loadComponents();
  }

  onQuery(query: string): void {
    this.query = query;
    this.filterChanges$.next();
  }

  onLicense(license: string): void {
    this.license = license;
    this.filterChanges$.next();
  }

  loadComponentsPage(pageNum: number): void {
    this.componentsPageNum = pageNum;
    this.loadComponents();
  }

  formatLabel(sbom: SbomItem): string {
    return `${FORMAT_LABELS[sbom.format] ?? sbom.format} ${sbom.specVersion}`;
  }

  sizeLabel(sbom: SbomItem): string {
    return ByteFormatter.formatBytes(sbom.sizeBytes, 1);
  }

  isPublished(sbom: SbomItem): boolean {
    return sbom.source === SbomSource.Published;
  }

  download(event?: Event): void {
    event?.stopPropagation();

    const sbom = this.selected;

    if (!sbom || this.downloading) {
      return;
    }

    this.downloading = true;
    this.fetchDocument(sbom)
      .pipe(
        finalize(() => {
          this.downloading = false;
        }),
      )
      .subscribe({
        next: (response) => {
          if (response.body) {
            saveBlob(response.body, this.fileNameOf(response, sbom));
          }
        },
        error: () => {},
      });
  }

  triggerScan(): void {
    this.triggering = true;
    const scoped = splitScopedArtifactName(this.artifactName);
    const trigger$ = scoped
      ? this.securityScansApi.triggerScopedVulnerabilityScan(
          scoped.scope,
          scoped.name,
          this.artifactVersion,
          this.repoName,
        )
      : this.securityScansApi.triggerVulnerabilityScan(this.artifactName, this.artifactVersion, this.repoName);

    trigger$
      .pipe(
        finalize(() => {
          this.triggering = false;
        }),
      )
      .subscribe({
        next: () => {
          this.toastService.show('Vulnerability scan triggered', 'success');
          this.state = 'running';
          this.pollLatestScan();
        },
        error: () => {},
      });
  }

  private refresh(): void {
    this.state = 'loading';
    this.sboms = [];
    this.selected = null;
    this.components = [];
    this.query = '';
    this.license = '';
    this.componentsPageNum = 0;
    this.stopPolling();

    this.fetchSboms().subscribe({
      next: (sboms) => {
        this.sboms = sboms ?? [];

        if (this.sboms.length) {
          this.selected = preferredSbom(this.sboms);
          this.state = 'ready';

          if (this.expanded) {
            this.loadComponents();
          }
        } else {
          this.explainMissingSbom();
        }
      },
      error: () => {
        this.state = 'hidden';
      },
    });
  }

  /**
   * Without an SBOM the card says why, from the newest scan; a format that is not scanned has no card. It waits for
   * the list of scanned types: a card that read it before the answer came would hide itself for a type that is
   * scanned (RPS-2820, found on the Cloud panel, where nothing else on the page asks for the list first).
   */
  private explainMissingSbom(): void {
    this.securityScanSupportService
      .isSupported(this.repoType)
      .pipe(
        take(1),
        switchMap((isSupported) => (isSupported ? this.fetchLatestScan().pipe(map((scan) => ({ scan }))) : of(null))),
      )
      .subscribe({
        next: (latest) => {
          if (!latest) {
            this.state = 'hidden';
            return;
          }

          this.state = stateOf(latest.scan);

          if (this.state === 'running') {
            this.pollLatestScan();
          }
        },
        error: () => {
          this.state = 'hidden';
        },
      });
  }

  private pollLatestScan(): void {
    this.stopPolling();
    this.pollingSub = pollUntilTerminal(
      () => this.fetchLatestScan(),
      (scan) => !scan || !ACTIVE_STATUSES.has(scan.status ?? ScanStatus.Completed),
      POLL_INTERVAL_MS,
    ).subscribe((scan) => {
      if (scan && !ACTIVE_STATUSES.has(scan.status ?? ScanStatus.Completed)) {
        this.refresh();
      }
    });
  }

  private stopPolling(): void {
    this.pollingSub?.unsubscribe();
    this.pollingSub = null;
  }

  private loadComponents(): void {
    const sbom = this.selected;

    if (!sbom) {
      return;
    }

    this.loadingComponents = true;
    this.fetchComponents(sbom)
      .pipe(
        finalize(() => {
          this.loadingComponents = false;
        }),
      )
      .subscribe({
        next: (response) => {
          this.components = response?.content ?? [];
          this.componentsTotalPages = response?.page?.totalPages ?? 0;
          this.componentsTotalCount = response?.page?.totalElements ?? this.components.length;
        },
        error: () => {},
      });
  }

  private fetchSboms(): Observable<SbomItem[]> {
    const scoped = splitScopedArtifactName(this.artifactName);

    return scoped
      ? this.sbomsApi.listScopedSboms(scoped.scope, scoped.name, this.artifactVersion, this.repoName)
      : this.sbomsApi.listSboms(this.artifactName, this.artifactVersion, this.repoName);
  }

  private fetchComponents(sbom: SbomItem): Observable<PagedModelSbomComponentItem> {
    const scoped = splitScopedArtifactName(this.artifactName);
    const license = this.license.trim() || undefined;
    const query = this.query.trim() || undefined;

    return scoped
      ? this.sbomsApi.listScopedSbomComponents(
          scoped.scope,
          scoped.name,
          this.artifactVersion,
          sbom.format,
          this.repoName,
          sbom.source,
          license,
          query,
          this.componentsPageNum,
          COMPONENTS_PAGE_SIZE,
        )
      : this.sbomsApi.listSbomComponents(
          this.artifactName,
          this.artifactVersion,
          sbom.format,
          this.repoName,
          sbom.source,
          license,
          query,
          this.componentsPageNum,
          COMPONENTS_PAGE_SIZE,
        );
  }

  private fetchDocument(sbom: SbomItem): Observable<HttpResponse<Blob>> {
    const scoped = splitScopedArtifactName(this.artifactName);

    return scoped
      ? this.sbomsApi.downloadScopedSbom(
          scoped.scope,
          scoped.name,
          this.artifactVersion,
          sbom.format,
          this.repoName,
          sbom.source,
          'response',
          false,
          DOWNLOAD_OPTIONS,
        )
      : this.sbomsApi.downloadSbom(
          this.artifactName,
          this.artifactVersion,
          sbom.format,
          this.repoName,
          sbom.source,
          'response',
          false,
          DOWNLOAD_OPTIONS,
        );
  }

  private fetchLatestScan(): Observable<VulnerabilityScanInfo | null> {
    const scoped = splitScopedArtifactName(this.artifactName);
    const page$: Observable<PagedModelVulnerabilityScanInfo> = scoped
      ? this.securityScansApi.listScopedVulnerabilityScans(
          scoped.scope,
          scoped.name,
          this.artifactVersion,
          this.repoName,
          0,
          1,
          ['createdAt,desc'],
        )
      : this.securityScansApi.listVulnerabilityScans(this.artifactName, this.artifactVersion, this.repoName, 0, 1, [
          'createdAt,desc',
        ]);

    return page$.pipe(map((page) => page?.content?.[0] ?? null));
  }

  private fileNameOf(response: HttpResponse<Blob>, sbom: SbomItem): string {
    const fromHeader = FILE_NAME_PATTERN.exec(response.headers.get('Content-Disposition') ?? '')?.[1];
    const stem = this.artifactName.replace(/^@/, '').replace(/[/:]/g, '-');

    return fromHeader ?? `${stem}-${this.artifactVersion}${FILE_SUFFIXES[sbom.format] ?? '.json'}`;
  }
}

/** The SBOM the card opens with: the publisher's CycloneDX, the scanner's, then any other. */
export function preferredSbom(sboms: SbomItem[]): SbomItem {
  const rank = (sbom: SbomItem): number =>
    (sbom.format === CYCLONEDX ? 0 : 2) + (sbom.source === SbomSource.Published ? 0 : 1);

  return [...sboms].sort((a, b) => rank(a) - rank(b))[0];
}

function stateOf(scan: VulnerabilityScanInfo | null): SbomState {
  if (!scan) {
    return 'notMade';
  }

  if (ACTIVE_STATUSES.has(scan.status ?? ScanStatus.Completed)) {
    return 'running';
  }

  return scan.status === ScanStatus.Failed ? 'failed' : 'missing';
}
