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
 * Typed `page.route` stubs for every security-scanning call of the panel (RPS-1259).
 *
 * Why stubs: all scanner UI (badges, the scan section, the Vulnerability Scanning toggle, the content
 * of `/security`) is gated by `GET /api/security/supported-repo-types`, which the e2e stack answers
 * with `[]` (`SECURITY_SCANNER=disabled`), and no scan endpoint has anything to say without a scanner.
 * A test stubs the calls it needs and lets everything else (repos, packages, settings, login) hit the
 * real backend.
 *
 * Typing: every body is built from the models generated out of `openapi-spec.yaml`
 * (`src/api/generated`, `pnpm gen:api`), and every helper takes those models as parameters, so a spec
 * change that renames or retypes a field breaks `tsc` here instead of silently rendering nothing.
 * The backend's `{ msgId, type, data }` envelope is the matching `RestResponse*` model.
 *
 * Rules a stub follows (so a test can rely on them):
 *  - Register it BEFORE the navigation that triggers the call: `SecurityScanSupportService` fetches
 *    `supported-repo-types` once per SPA load, and a list fetches its summary as soon as it renders.
 *    After a `page.reload()` the SPA asks again, and the newest registered route for a URL wins, so a
 *    test can re-stub and reload to flip an answer.
 *  - It is idempotent: the answer depends on the request and on the state object the test passed in,
 *    never on how many times it was asked (the SPA may load twice and polls on its own timer). Handles
 *    only COUNT calls, for assertions.
 *  - It answers `GET` only (`POST` for the scan trigger) and `fallback()`s anything else to the
 *    next route or the real backend.
 *  - `fixtures`' teardown (`security-fixtures.ts`) unroutes everything the page registered.
 */
import { randomUUID } from 'node:crypto';

import type { Page, Route } from '@playwright/test';

import type { RepoType as PanelRepoType } from '../api/panel-backend.js';

import {
  FixStatus,
  RepoType,
  ScanStatus,
  Severity,
  type PagedModelVulnerabilityFindingInfo,
  type PagedModelVulnerabilityScanInfo,
  type RecentScannedVersion,
  type RepoSecurityDetail,
  type RepoSecuritySummary,
  type PagedModelSbomComponentItem,
  type SbomComponentItem,
  type SbomItem,
  SbomSource,
  type ScanOverview,
  type SecurityScansSummary,
  type VersionSecuritySummary,
  type VulnerabilityFindingInfo,
  type VulnerabilityScanDetail,
  type VulnerabilityScanInfo,
} from './stub-models.js';
import { escapeRegExp, repoApiPath } from './routes.js';
import { fulfillJson, fulfillText } from './stub-responses.js';

export { FixStatus, RepoType, SbomSource, ScanStatus, Severity };
export type {
  RecentScannedVersion,
  SbomComponentItem,
  SbomItem,
  RepoSecurityDetail,
  RepoSecuritySummary,
  ScanOverview,
  SecurityScansSummary,
  VersionSecuritySummary,
  VulnerabilityFindingInfo,
  VulnerabilityScanDetail,
  VulnerabilityScanInfo,
};

// ---------------------------------------------------------------------------------------------
// Plumbing
// ---------------------------------------------------------------------------------------------

/** What a stub tells a test: the requests it has answered (in order), for "the panel asked for X". */
export interface StubHandle {
  /** Every request URL the stub answered, oldest first. */
  readonly calls: readonly URL[];
  /** How many requests it answered. */
  readonly count: number;
  /** The newest answered URL, or undefined before the first request. */
  last(): URL | undefined;
}

class Handle implements StubHandle {
  readonly calls: URL[] = [];

  get count(): number {
    return this.calls.length;
  }

  last(): URL | undefined {
    return this.calls[this.calls.length - 1];
  }
}

/** Answers 200 with `body`, the bare resource (Decision 5: no envelope), an instance of a generated model: never `unknown`. */
async function json<R extends object>(route: Route, body: R): Promise<void> {
  await fulfillJson<R>(route, 200, body);
}

/**
 * Routes `GET`s (or `method`) whose pathname matches `pattern` to `answer`. Regex groups are the
 * URL-DECODED path parameters (`%40scope%2Fname` -> `@scope/name`). Any other method falls through.
 */
async function stub(
  page: Page,
  pattern: RegExp,
  answer: (route: Route, url: URL, params: string[]) => Promise<void>,
  method: 'GET' | 'POST' = 'GET',
  handle: Handle = new Handle(),
): Promise<Handle> {
  await page.route(
    (url) => pattern.test(url.pathname),
    async (route) => {
      const request = route.request();
      if (request.method() !== method) {
        await route.fallback();
        return;
      }
      const url = new URL(request.url());
      const match = pattern.exec(url.pathname);
      const params = (match?.slice(1) ?? []).map((part) => decodeURIComponent(part));
      handle.calls.push(url);
      await answer(route, url, params);
    },
  );
  return handle;
}

/**
 * `stub` for an artifact route, which has two shapes: `/artifacts/{name}/...` and, for a scoped npm
 * package, `/scopes/{scope}/artifacts/{name}/...`. `answer` always gets `[repo, artifact, ...rest]`, with
 * the scoped form re-joined to the panel's artifact key `@scope/name`; one handle counts both.
 */
async function stubArtifact(
  page: Page,
  patterns: { plain: RegExp; scoped: RegExp },
  answer: (route: Route, url: URL, params: string[]) => Promise<void>,
  method: 'GET' | 'POST' = 'GET',
): Promise<Handle> {
  const handle = new Handle();
  await stub(page, patterns.plain, answer, method, handle);
  await stub(
    page,
    patterns.scoped,
    (route, url, [repo, scope, name, ...rest]) =>
      answer(route, url, [repo, `@${scope}/${name}`, ...rest]),
    method,
    handle,
  );
  return handle;
}

const SEG = '([^/]+(?:%2F[^/]+)*)';
const SEG_MARK = '\u0001';

/**
 * `^<repoApiPath(repo, ...segments)>$` with a `SEG` capture group for the repo and for each `:param`
 * in `segments`. Built from `repoApiPath`, so Repsy Cloud's owner is part of the pattern (`/api/repos/
 * <owner>/<repo>/...`); the owner and the literal segments are escaped. Read when the pattern is used,
 * never at import ("Import time is not run time", README): Cloud's `repoApiPath` needs `REPSY_REPO_OWNER`.
 */
function repoApiPattern(...segments: string[]): RegExp {
  const path = repoApiPath(SEG_MARK, ...segments.map((s) => (s === ':' ? SEG_MARK : s)));
  return new RegExp(`^${escapeRegExp(path).replaceAll(SEG_MARK, SEG)}$`);
}

/** Path patterns of every security call, straight from `openapi-spec.yaml`. */
export const SECURITY_PATHS = {
  supportedRepoTypes: /^\/api\/security\/supported-repo-types$/,
  scans: /^\/api\/security\/scans$/,
  scansSummary: /^\/api\/security\/scans\/summary$/,
  repoSummary: /^\/api\/repos\/security-summary$/,
  // The repo-scoped ones are getters: see `repoApiPattern` (the owner is read at call time).
  get artifactsSummary() {
    return repoApiPattern('artifacts', 'security-summary');
  },
  get versionsSummary() {
    return repoApiPattern('artifacts', ':', 'security-summary');
  },
  get repoDetail() {
    return repoApiPattern('security-detail');
  },
  get artifactDetail() {
    return repoApiPattern('artifacts', ':', 'security-detail');
  },
  get versionScans() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'scans');
  },
  get scanOverview() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'scan-overview');
  },
  get triggerScan() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'scan');
  },
  // A scoped npm package lives under /scopes/{scope}/artifacts/{name}, never as one `@scope%2Fname` segment.
  get scopedVersionsSummary() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'security-summary');
  },
  get scopedArtifactDetail() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'security-detail');
  },
  get scopedVersionScans() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'versions', ':', 'scans');
  },
  get scopedScanOverview() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'versions', ':', 'scan-overview');
  },
  get scopedTriggerScan() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'versions', ':', 'scan');
  },
  get scanDetail() {
    return repoApiPattern('scans', ':');
  },
  get sboms() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'sboms');
  },
  get sbomDocument() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'sboms', ':');
  },
  get sbomComponents() {
    return repoApiPattern('artifacts', ':', 'versions', ':', 'sboms', ':', 'components');
  },
  get scopedSboms() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'versions', ':', 'sboms');
  },
  get scopedSbomDocument() {
    return repoApiPattern('scopes', ':', 'artifacts', ':', 'versions', ':', 'sboms', ':');
  },
  get scopedSbomComponents() {
    return repoApiPattern(
      'scopes',
      ':',
      'artifacts',
      ':',
      'versions',
      ':',
      'sboms',
      ':',
      'components',
    );
  },
  get scanFindings() {
    return repoApiPattern('scans', ':', 'findings');
  },
};

// ---------------------------------------------------------------------------------------------
// Builders (models with sensible defaults, so a test states only what it asserts on)
// ---------------------------------------------------------------------------------------------

const SEVERITY_RANK: Record<Severity, number> = {
  [Severity.CRITICAL]: 0,
  [Severity.HIGH]: 1,
  [Severity.MEDIUM]: 2,
  [Severity.LOW]: 3,
  [Severity.UNKNOWN]: 4,
};

/** Severity counters of a list of findings (the shape of `ScanOverview`/`SecurityScansSummary`). */
export function severityCounts(severities: readonly (Severity | undefined)[]): {
  criticalCount: number;
  highCount: number;
  mediumCount: number;
  lowCount: number;
  unknownCount: number;
  totalCount: number;
} {
  const count = (severity: Severity): number => severities.filter((s) => s === severity).length;
  return {
    criticalCount: count(Severity.CRITICAL),
    highCount: count(Severity.HIGH),
    mediumCount: count(Severity.MEDIUM),
    lowCount: count(Severity.LOW),
    unknownCount: count(Severity.UNKNOWN),
    totalCount: severities.length,
  };
}

/** A finding. `cveId` defaults to a unique-looking `CVE-2026-<n>`. */
export function finding(
  severity: Severity,
  overrides: Partial<VulnerabilityFindingInfo> = {},
): VulnerabilityFindingInfo {
  const id = overrides.id ?? randomUUID();
  return {
    id,
    cveId: `CVE-2026-${1000 + (Math.abs(hash(id)) % 9000)}`,
    severity,
    packageName: 'lodash',
    packageVersion: '4.17.10',
    fixedVersion: '4.17.21',
    description: 'A stubbed finding',
    referenceUrl: null,
    fixStatus: FixStatus.FIXED,
    cvssScore: null,
    cvssVector: null,
    ...overrides,
  };
}

function hash(text: string): number {
  let value = 0;
  for (const char of text) {
    value = (value * 31 + char.charCodeAt(0)) | 0;
  }
  return value;
}

/** Findings for a list of severities, e.g. `findings(['CRITICAL', 'HIGH', 'HIGH'])`. */
export function findings(severities: readonly Severity[]): VulnerabilityFindingInfo[] {
  return severities.map((severity, index) =>
    finding(severity, { cveId: `CVE-2026-${String(index + 1).padStart(4, '0')}` }),
  );
}

/** A row of the cross-repo scan list (`/security`). */
export function scanInfo(
  overrides: Omit<Partial<VulnerabilityScanInfo>, 'repoType'> & { repoType?: PanelRepoType } = {},
): VulnerabilityScanInfo {
  return {
    id: randomUUID(),
    repoName: 'stub-repo',
    repoType: RepoType.NPM,
    artifactName: 'stub-package',
    artifactVersion: '1.0.0',
    status: ScanStatus.COMPLETED,
    highestSeverity: Severity.HIGH,
    scannerName: 'stub-scanner',
    scannerVersion: '1.0.0',
    errorMessage: null,
    createdAt: '2026-09-01T10:00:00Z',
    startedAt: '2026-09-01T10:00:01Z',
    completedAt: '2026-09-01T10:00:09Z',
    ...(overrides as Partial<VulnerabilityScanInfo>),
  };
}

// ---------------------------------------------------------------------------------------------
// Gate: which repo types have a scanner
// ---------------------------------------------------------------------------------------------

/**
 * `GET /api/security/supported-repo-types`: the single gate of all scanner UI. `[]` is the real
 * answer with the scanner disabled (the e2e default), which hides every scanner control.
 */
export function stubSupportedRepoTypes(
  page: Page,
  types: readonly PanelRepoType[],
): Promise<StubHandle> {
  const body = [...types];
  return stub(page, SECURITY_PATHS.supportedRepoTypes, (route) => json(route, body));
}

// ---------------------------------------------------------------------------------------------
// Summaries behind the badges and the dashboard
// ---------------------------------------------------------------------------------------------

/**
 * `GET /api/repos/security-summary[?repoNames=a,b]`: one entry per repo. With `repoNames` (the repo
 * list) only the entries asked for are returned; without (the dashboard) all of them. A repo not in
 * `summaries` has no entry, exactly like a repo the scanner never saw.
 */
export function stubRepoSecuritySummary(
  page: Page,
  summaries: Readonly<Record<string, Partial<RepoSecuritySummary>>>,
): Promise<StubHandle> {
  return stub(page, SECURITY_PATHS.repoSummary, (route, url) => {
    const asked = url.searchParams.get('repoNames');
    const names = asked ? asked.split(',') : Object.keys(summaries);
    const data: Record<string, Partial<RepoSecuritySummary>> = {};
    for (const name of names) {
      if (name in summaries) {
        data[name] = summaries[name];
      }
    }
    return json(route, data);
  });
}

/**
 * `GET /api/repos/{repo}/artifacts/security-summary`: one entry per artifact of `repoName`, keyed by
 * the panel's artifact key (maven `group:artifact`, npm `@scope/name`, docker image, pypi name).
 */
export function stubArtifactSecuritySummary(
  page: Page,
  repoName: string,
  summaries: Readonly<Record<string, Partial<VersionSecuritySummary>>>,
): Promise<StubHandle> {
  return stub(page, SECURITY_PATHS.artifactsSummary, (route, _url, [repo]) =>
    repo === repoName ? json(route, { ...summaries }) : route.fallback(),
  );
}

/**
 * `GET /api/repos/{repo}/artifacts/{artifact}/security-summary`: one entry per VERSION (docker: per
 * tag) of any artifact of `repoName`, keyed by the version name.
 */
export function stubVersionSecuritySummary(
  page: Page,
  repoName: string,
  summaries: Readonly<Record<string, Partial<VersionSecuritySummary>>>,
): Promise<StubHandle> {
  return stubArtifact(
    page,
    { plain: SECURITY_PATHS.versionsSummary, scoped: SECURITY_PATHS.scopedVersionsSummary },
    (route, _url, [repo]) => (repo === repoName ? json(route, { ...summaries }) : route.fallback()),
  );
}

/** `GET /api/repos/{repo}/security-detail`: the repo badge's modal (breakdown + recent scans). */
export function stubRepoSecurityDetail(
  page: Page,
  repoName: string,
  detail: RepoSecurityDetail,
): Promise<StubHandle> {
  return stub(page, SECURITY_PATHS.repoDetail, (route, _url, [repo]) =>
    repo === repoName ? json(route, detail) : route.fallback(),
  );
}

/** `GET /api/repos/{repo}/artifacts/{artifact}/security-detail`: the package badge's modal. */
export function stubArtifactSecurityDetail(
  page: Page,
  repoName: string,
  detail: RepoSecurityDetail,
): Promise<StubHandle> {
  return stubArtifact(
    page,
    { plain: SECURITY_PATHS.artifactDetail, scoped: SECURITY_PATHS.scopedArtifactDetail },
    (route, _url, [repo]) => (repo === repoName ? json(route, detail) : route.fallback()),
  );
}

// ---------------------------------------------------------------------------------------------
// The scan section of a version detail page
// ---------------------------------------------------------------------------------------------

/** One scan of a version, newest first in a `ScanScript`. */
export interface ScriptedScan {
  id: string;
  status: ScanStatus;
  /** What the scan reports once (and only once) it is COMPLETED. */
  findings: VulnerabilityFindingInfo[];
  createdAt: string;
  startedAt: string | null;
  completedAt: string | null;
}

export interface ScriptedScanInit {
  status: ScanStatus;
  findings?: VulnerabilityFindingInfo[];
}

/**
 * The scan history of one version (empty = never scanned), driven by the TEST: `setStatus()` moves the newest scan along
 * PENDING -> QUEUED -> RUNNING -> COMPLETED/FAILED, `rescan()` adds a newer scan, and every stubbed
 * endpoint (`stubVersionScans`) answers from this one state. The SPA polls the scan detail every 3 s
 * while it is unfinished, so a test flips a status and then waits (bounded) for the panel to show it.
 *
 * Semantics mirrored from the backend's contract (`openapi-spec.yaml`): the overview's `scanId` and
 * `status` describe the NEWEST scan of any status, its counters describe the newest COMPLETED scan
 * (all zero, `lastCompletedAt` null, while nothing has completed), and a scan lists findings only
 * once it is COMPLETED.
 */
export class ScanScript {
  /** Newest first. */
  readonly scans: ScriptedScan[];
  /** Requests answered per endpoint, for "the panel polled". */
  readonly calls = { list: 0, overview: 0, detail: 0, findings: 0, trigger: 0 };
  private clock = Date.parse('2026-09-01T10:00:00Z');

  /** `initial` is newest first. */
  constructor(...initial: ScriptedScanInit[]) {
    // Created oldest first so the clock advances with age; kept newest first.
    this.scans = [...initial]
      .reverse()
      .map((init) => this.makeScan(init))
      .reverse();
  }

  private makeScan(init: ScriptedScanInit): ScriptedScan {
    this.clock += 60_000;
    const created = new Date(this.clock).toISOString();
    const done = init.status === ScanStatus.COMPLETED || init.status === ScanStatus.FAILED;
    const started =
      init.status === ScanStatus.PENDING || init.status === ScanStatus.QUEUED ? null : created;
    return {
      id: randomUUID(),
      status: init.status,
      findings: init.findings ?? [],
      createdAt: created,
      startedAt: started,
      completedAt: done ? new Date(this.clock + 8_000).toISOString() : null,
    };
  }

  /** The newest scan of any status; a script with no scans is a version that was never scanned. */
  get newest(): ScriptedScan {
    if (this.scans.length === 0) {
      throw new Error('this ScanScript has no scans yet (a version that was never scanned)');
    }
    return this.scans[0];
  }

  /** Moves the NEWEST scan to `status` (COMPLETED reveals its findings). */
  setStatus(status: ScanStatus): void {
    const scan = this.newest;
    scan.status = status;
    scan.startedAt =
      status === ScanStatus.PENDING || status === ScanStatus.QUEUED
        ? null
        : (scan.startedAt ?? new Date(Date.parse(scan.createdAt) + 1_000).toISOString());
    scan.completedAt =
      status === ScanStatus.COMPLETED || status === ScanStatus.FAILED
        ? new Date(Date.parse(scan.createdAt) + 8_000).toISOString()
        : null;
  }

  /** Adds a newer scan (what `POST .../scan` does) and returns it. */
  rescan(init: ScriptedScanInit = { status: ScanStatus.PENDING }): ScriptedScan {
    const scan = this.makeScan(init);
    this.scans.unshift(scan);
    return scan;
  }

  scanById(id: string): ScriptedScan | undefined {
    return this.scans.find((scan) => scan.id === id);
  }

  /** The findings a scan currently reports: its own once COMPLETED, none before. */
  reportedFindings(scan: ScriptedScan): VulnerabilityFindingInfo[] {
    return scan.status === ScanStatus.COMPLETED ? scan.findings : [];
  }

  private newestCompleted(): ScriptedScan | undefined {
    return this.scans.find((scan) => scan.status === ScanStatus.COMPLETED);
  }

  overview(): Partial<ScanOverview> {
    if (this.scans.length === 0) {
      // The panel only asks for the overview of a version that has scans; never-scanned is `{}`.
      return {};
    }
    const newest = this.newest;
    const completed = this.newestCompleted();
    return {
      scanId: newest.id,
      status: newest.status,
      scannedAt: newest.completedAt,
      lastCompletedAt: completed?.completedAt ?? null,
      ...severityCounts((completed?.findings ?? []).map((f) => f.severity)),
    };
  }

  detail(scan: ScriptedScan, repoName: string, artifactName: string, version: string) {
    const detail: VulnerabilityScanDetail = {
      id: scan.id,
      repoName,
      artifactName,
      artifactVersion: version,
      status: scan.status,
      scannerName: 'stub-scanner',
      scannerVersion: '1.0.0',
      errorMessage: scan.status === ScanStatus.FAILED ? 'stubbed scanner failure' : null,
      createdAt: scan.createdAt,
      startedAt: scan.startedAt,
      completedAt: scan.completedAt,
    };
    return detail;
  }

  info(
    scan: ScriptedScan,
    repoName: string,
    artifactName: string,
    version: string,
    repoType: PanelRepoType,
  ): VulnerabilityScanInfo {
    const worst = [...this.reportedFindings(scan)].sort(
      (a, b) => SEVERITY_RANK[a.severity!] - SEVERITY_RANK[b.severity!],
    )[0];
    return {
      id: scan.id,
      repoName,
      repoType: repoType as RepoType,
      artifactName,
      artifactVersion: version,
      status: scan.status,
      highestSeverity: worst?.severity,
      scannerName: 'stub-scanner',
      scannerVersion: '1.0.0',
      errorMessage: scan.status === ScanStatus.FAILED ? 'stubbed scanner failure' : null,
      createdAt: scan.createdAt,
      startedAt: scan.startedAt,
      completedAt: scan.completedAt,
    };
  }
}

/** Reads the flat `page`, `size` and `sort` query parameters every paged panel list takes (RPS-1269). */
export function pagingOf(url: URL): {
  page: number;
  size: number;
  sortDirection: 'ASC' | 'DESC';
} {
  const sort = url.searchParams.get('sort') ?? '';
  return {
    page: Number(url.searchParams.get('page') ?? 0),
    size: Number(url.searchParams.get('size') ?? 10),
    sortDirection: /,\s*desc/i.test(sort) ? 'DESC' : 'ASC',
  };
}

function pageOf<T>(items: readonly T[], page: number, size: number) {
  return {
    content: items.slice(page * size, (page + 1) * size),
    page: {
      size,
      number: page,
      totalElements: items.length,
      totalPages: Math.ceil(items.length / size),
    },
  };
}

export interface VersionScansHandle {
  readonly script: ScanScript;
  readonly list: StubHandle;
  readonly overview: StubHandle;
  readonly detail: StubHandle;
  readonly findings: StubHandle;
  readonly trigger: StubHandle;
}

/**
 * Every call the scan section makes for ANY version of ANY artifact of `repoName` (a test seeds one
 * package in a fresh repo, so the artifact key needs no spelling out; pypi normalises names):
 * the history, the overview, one scan's detail, its findings, and `POST .../scan` (which adds a
 * PENDING scan to the script, like the backend's "Re-scan").
 *
 * `repoType` is only echoed into the history rows.
 */
export async function stubVersionScans(
  page: Page,
  repoName: string,
  script: ScanScript,
  repoType: PanelRepoType = RepoType.NPM,
): Promise<VersionScansHandle> {
  const mine = (repo: string): boolean => repo === repoName;

  const list = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.versionScans, scoped: SECURITY_PATHS.scopedVersionScans },
    (route, url, [repo, artifact, version]) => {
      if (!mine(repo)) {
        return route.fallback();
      }
      script.calls.list++;
      const { page: pageNumber, size } = pagingOf(url);
      const rows = script.scans.map((scan) => script.info(scan, repo, artifact, version, repoType));
      return json(route, pageOf(rows, pageNumber, size) satisfies PagedModelVulnerabilityScanInfo);
    },
  );

  const overview = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.scanOverview, scoped: SECURITY_PATHS.scopedScanOverview },
    (route, _url, [repo]) => {
      if (!mine(repo)) {
        return route.fallback();
      }
      script.calls.overview++;
      return json(route, script.overview());
    },
  );

  const detail = await stub(page, SECURITY_PATHS.scanDetail, async (route, _url, [repo, id]) => {
    const scan = script.scanById(id);
    if (!mine(repo) || !scan) {
      return route.fallback();
    }
    script.calls.detail++;
    // The path carries no artifact or version; the panel only reads status and timestamps here.
    return json(route, script.detail(scan, repo, 'artifact', 'version'));
  });

  const findingsHandle = await stub(page, SECURITY_PATHS.scanFindings, (route, url, [repo, id]) => {
    const scan = script.scanById(id);
    if (!mine(repo) || !scan) {
      return route.fallback();
    }
    script.calls.findings++;
    const { page: pageNumber, size, sortDirection } = pagingOf(url);
    const ordered = [...script.reportedFindings(scan)].sort(
      (a, b) =>
        (SEVERITY_RANK[a.severity!] - SEVERITY_RANK[b.severity!]) *
        (sortDirection === 'ASC' ? 1 : -1),
    );
    return json(
      route,
      pageOf(ordered, pageNumber, size) satisfies PagedModelVulnerabilityFindingInfo,
    );
  });

  const trigger = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.triggerScan, scoped: SECURITY_PATHS.scopedTriggerScan },
    (route, _url, [repo]) => {
      if (!mine(repo)) {
        return route.fallback();
      }
      script.calls.trigger++;
      const scan = script.rescan();
      // 202: the scan runs later; the Location is its status resource and the body is empty.
      return route.fulfill({
        status: 202,
        headers: { Location: repoApiPath(repo, 'scans', scan.id) },
      });
    },
    'POST',
  );

  return { script, list, overview, detail, findings: findingsHandle, trigger };
}

// ---------------------------------------------------------------------------------------------
// The SBOM of a version (RPS-2817)
// ---------------------------------------------------------------------------------------------

/** An SBOM list row with defaults; a test states the fields it asserts on. */
export function sbomItem(init: Partial<SbomItem> = {}): SbomItem {
  return {
    format: 'cyclonedx',
    specVersion: '1.6',
    source: SbomSource.GENERATED,
    componentCount: 3,
    sizeBytes: 2048,
    sha256: 'ab'.repeat(32),
    createdAt: '2026-12-04T10:00:00Z',
    scanId: null,
    ...init,
  };
}

/** A component row with defaults. */
export function sbomComponent(
  name: string,
  init: Partial<SbomComponentItem> = {},
): SbomComponentItem {
  return {
    name,
    version: '1.0.0',
    purl: `pkg:npm/${name}@1.0.0`,
    type: 'library',
    licenses: ['MIT'],
    findingCount: 0,
    ...init,
  };
}

/** What `stubVersionSboms` answers; a test changes it and reloads to move the card on. */
export interface SbomState {
  sboms: SbomItem[];
  components: SbomComponentItem[];
  /** The body of the download. */
  document: string;
}

export interface VersionSbomsHandle {
  readonly list: StubHandle;
  readonly components: StubHandle;
  readonly download: StubHandle;
}

/**
 * The SBOM calls of the version pages of `repoName`: the list, the components (filtered by `q` on
 * name or purl and by `license`, exactly, case-insensitive, like the backend, and paged), and the
 * download, `attachment; filename="sbom.cdx.json"`.
 */
export async function stubVersionSboms(
  page: Page,
  repoName: string,
  state: SbomState,
): Promise<VersionSbomsHandle> {
  const mine = (repo: string): boolean => repo === repoName;

  const list = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.sboms, scoped: SECURITY_PATHS.scopedSboms },
    (route, _url, [repo]) =>
      mine(repo) ? fulfillJson<SbomItem[]>(route, 200, state.sboms) : route.fallback(),
  );

  const components = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.sbomComponents, scoped: SECURITY_PATHS.scopedSbomComponents },
    (route, url, [repo]) => {
      if (!mine(repo)) {
        return route.fallback();
      }
      const q = url.searchParams.get('q')?.toLowerCase();
      const license = url.searchParams.get('license')?.toLowerCase();
      const matching = state.components.filter(
        (item) =>
          (!q ||
            item.name.toLowerCase().includes(q) ||
            (item.purl ?? '').toLowerCase().includes(q)) &&
          (!license || item.licenses.some((name) => name.toLowerCase() === license)),
      );
      const { page: pageNumber, size } = pagingOf(url);
      return json(route, pageOf(matching, pageNumber, size) satisfies PagedModelSbomComponentItem);
    },
  );

  const download = await stubArtifact(
    page,
    { plain: SECURITY_PATHS.sbomDocument, scoped: SECURITY_PATHS.scopedSbomDocument },
    (route, _url, [repo]) =>
      mine(repo)
        ? fulfillText(route, 200, state.document, 'application/vnd.cyclonedx+json', {
            'Content-Disposition': 'attachment; filename="sbom.cdx.json"',
            // A panel on another origin than the API (Repsy Cloud runs this suite) reads the name only when the
            // backend exposes the header, as both backends' CORS configuration does (RPS-2820).
            'Access-Control-Expose-Headers': 'Content-Disposition',
          })
        : route.fallback(),
  );

  return { list, components, download };
}

// ---------------------------------------------------------------------------------------------
// The /security page
// ---------------------------------------------------------------------------------------------

/**
 * `GET /api/security/scans`: the cross-repo scan list, filtered and paged like the backend does it
 * (`severity` = the scan's highest severity, `repoType`, `repoName` = case-insensitive substring,
 * `page`, `size`). The substring rule and the newest-first order are THIS stub's assumptions; what a
 * test asserts about them is the request the panel sent (`handle.last()`) and the rows it drew.
 */
export function stubSecurityScans(
  page: Page,
  scans: readonly VulnerabilityScanInfo[],
): Promise<StubHandle> {
  return stub(page, SECURITY_PATHS.scans, (route, url) => {
    const severity = url.searchParams.get('severity');
    const repoType = url.searchParams.get('repoType');
    const repoName = url.searchParams.get('repoName')?.toLowerCase();
    const size = Number(url.searchParams.get('size') ?? 10);
    const pageNumber = Number(url.searchParams.get('page') ?? 0);
    const matching = scans
      .filter((scan) => !severity || scan.highestSeverity === severity)
      .filter((scan) => !repoType || scan.repoType === repoType)
      .filter((scan) => !repoName || scan.repoName?.toLowerCase().includes(repoName))
      .sort((a, b) => Date.parse(b.createdAt ?? '') - Date.parse(a.createdAt ?? ''));
    return json(route, pageOf(matching, pageNumber, size));
  });
}

/** `GET /api/security/scans/summary`: the Severity Distribution card (doughnut and badges). */
export function stubSecurityScansSummary(
  page: Page,
  summary: SecurityScansSummary,
): Promise<StubHandle> {
  return stub(page, SECURITY_PATHS.scansSummary, (route) => json(route, summary));
}
