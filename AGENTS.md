# AGENTS.md

Guidance for AI coding agents working in this repository.

## What this repository is

Repsy is an open-source universal package repository (Maven, npm, PyPI, Docker, Cargo, Go, Helm,
NuGet, Ruby). It is a Spring Boot 4 backend plus an Angular frontend. `README.md` has the quick
start and the development setup; everything an operator or user needs is at
[docs.repsy.io/os](https://docs.repsy.io/os/).

## Modules

| Path | Purpose |
| --- | --- |
| `config/` | `checkstyle.xml`, the Checkstyle config of every module (a copy of `repsy-core`'s, see "repsy-core version") |
| `repsy-backend/` | Spring Boot application (`io.repsy.os`): `panel/` (web UI API, e.g. `profile`, `auth`), `server/` (repository serving), `spa/`, `config/` |
| `libs/` | Shared libraries: `protocol-router`, `multiport`, `storage`, `scanner-client`, `sso`, `test-support` |
| `repsy-protocols/` | One module per package format, plus `shared` |
| `repsy-frontend/` | Angular app (pnpm) |
| `repsy-scanner-trivy/` | Optional standalone vulnerability-scanner service; not part of the root Maven reactor |
| `e2e/` | Playwright + TypeScript end-to-end harness (real `mvn`, `npm`, `cargo`, `docker`... clients against a running Repsy, plus a UI suite); not part of the Maven reactor. See `e2e/README.md` |

The root reactor (`pom.xml`) builds `repsy-backend`, `libs`, `repsy-protocols` and `repsy-frontend`.

## Related repositories

Repsy is spread over three repositories under the `repsyio` GitHub organisation:

| Repository | What lives there | How it relates to this one |
| --- | --- | --- |
| [`repsy`](https://github.com/repsyio/repsy) (this one) | The application: backend, frontend, protocol modules, scanner, e2e | |
| [`repsy-core`](https://github.com/repsyio/repsy-core) | Shared parent POM (`core-parent`: plugins, quality gates, Java/Maven enforcement), BOM (`core-bom`: dependency versions) and small shared libraries (`core-event`, `core-error-handling`, `core-response`, `core-uuidv7`) | Consumed here as a released version from `repo.repsy.io` (it was the `core/` git submodule until RPS-2265). See "repsy-core version" below |
| [`repsy-docs`](https://github.com/repsyio/repsy-docs) | The user documentation, published at [docs.repsy.io](https://docs.repsy.io) | Not vendored. The pages of this product are in `content-os/` (and `shared/`, for text that is the same for Repsy Cloud), published under [docs.repsy.io/os](https://docs.repsy.io/os/) |

- A change to how a build is configured, a dependency version or a shared library belongs in
  `repsy-core`, not here. Release it there first (**Release | Core**), then bump the version here.
- A change to user-visible behaviour (a protocol's client configuration, a panel feature, a
  documented setting or status code) needs a matching `repsy-docs` PR. Tests that pin documented
  behaviour name the docs issue they follow (for example `DeployTokenPasswordOnlyIT` cites
  `repsy-docs #42`), so read those before changing such a behaviour.
- **The operator documentation is in `repsy-docs` too (RPS-1398)**: installation, every environment
  variable (`content-os/installation/configuration-reference`), upgrade notes
  (`content-os/administration/upgrading-repsy-open-source`), HTTPS, reverse proxy, backups, scanning and
  troubleshooting. A new or changed setting, default or breaking change needs its `repsy-docs` PR,
  linked from the PR here. `README.md` keeps only the quick start, links and the development setup:
  do not add operator text to it. Keep its `Configuration` and `Upgrading` headings, because the Helm
  chart's README links to them.

### Repsy OS and Repsy Cloud: one codebase, worked on in both directions

Repsy Cloud (the `repsy-cloud` application in the [`repsy-mono`](https://github.com/repsyio/repsy-mono)
repository, usually checked out at `../repsy-mono/repsy/repsy-cloud`) serves the same package
formats and panel API as this repository. Treat the two as **one codebase with two homes**: an
improvement made on either side belongs on the other too.

- **Look across before you finish.** When you fix a bug, tighten a validation, add an e2e case or
  write a better test helper here, check whether Cloud has the same defect or gap. If it does, apply
  the change there as well, or file a Jira story for it (search first) and name it in the PR. A
  protocol fix that lands on one side only is a divergence someone pays for later.
- **The reverse holds.** When Cloud has something better (a fix, a protocol edge case, an e2e
  scenario, a helper, a documented behaviour), bring it here instead of rediscovering it. A Cloud test
  that finds a bug is evidence about code Cloud shares with this repository, so it becomes a test or a
  ticket here.
- **Change shared contracts on both sides.** SPI changes in the protocol modules and `libs/`, and
  panel API changes, have to reach Cloud (the "Cloud sync" stories track them): do not change such a
  contract here and leave Cloud to find out.
- **Say so when a difference is deliberate.** Cloud-only concerns (hosted storage, tenancy) are not
  ported here, and OS-only ones (embedded H2, single-node install) are not forced onto Cloud. Note
  the reason in the code or the PR so a deliberate difference does not read as drift.
- **The e2e UI suite is shared: write specs for both targets.** Cloud runs `e2e/tests/ui` verbatim
  against a multi-tenant stack, where panel API and file URLs carry the owner
  (`/api/repos/<owner>/<repo>/...`, `/<owner>/<repo>/<path>`) while OS has a single owner and omits it.
  A spec or page object must never hard-code either shape: build URLs through the target helpers
  (`repoRoute`, `repoPath`/`repoUrl`, `target.urlScheme`), whose OS implementation returns today's
  owner-less strings. Do not widen a matcher into an owner-tolerant regex to make a test pass on
  Cloud; that hides a wrong or missing owner. If no helper exists for the URL you need (the panel
  API path is the known gap), add one to the target layer instead of inlining the path.
- **The repositories stay separate.** A change lands through the pull request flow of the repository
  it belongs to, under that repository's review and merge rules. Do not merge in the other repository
  without the owner's go-ahead.

## Architecture

### Runtime shape

One Spring Boot process (`RepsyApplication`) serves two HTTP ports, set up by the `multiport`
library (`libs/multiport`, `@EnableMultiport`, `@RestApiPort`):

| Port | Default | Serves |
| --- | --- | --- |
| `api` | 8080 (`API_PORT`) | The panel REST API (`/api/...`) and the Angular single-page app (`spa/`) |
| main | 9090 (`SERVER_PORT`) | The package-format wire protocols (`mvn deploy`, `npm publish`, `docker push`...) |

Optional HTTPS listeners sit beside them (8443 aliased to `api`, 9443 to the main port); HTTP is never
turned off. The frontend is built into the same image and served by the backend, so a plain install
is one container plus, optionally, PostgreSQL (embedded H2 is the default) and the scanner service.

### Two request paths

- **Panel (`api` port).** Angular calls the REST API implemented in `repsy-backend/.../panel/` (`auth`,
  `profile`) and in the `ui/` packages of each protocol and of `server/security/scan/`. The contract
  is `openapi-spec.yaml` (see "API spec").
- **Protocol (main port).** `ProtocolRouterController` (`libs/protocol-router`) is a catch-all
  `@RequestMapping("/**")`. Each package format contributes a `ProtocolProvider` and a set of
  `ProtocolMethodHandler`s, each with a `PathParser`. The router asks the parsers of the handlers
  registered for the HTTP method, the first one that recognises the URL builds the `ProtocolContext`,
  and that handler serves the request. Pre-processors (for example `MavenAuthPreProcessor`)
  authenticate the caller before the handler runs. Post-processors (`ProtocolProcessor`s ordered by
  priority) run after it, for example `UsagePostProcessor` and `ArtifactPushedEventPostProcessor`;
  by default they are skipped when the handler failed unless they opt in with `runsOnFailure()`.

### Module layout

- **`libs/`** has no Repsy domain knowledge: `protocol-router` (the routing above), `multiport`
  (several Tomcat connectors and per-port controller mapping), `storage`
  (`storage-gateway` defines `StorageStrategy`, a path-based API where deletes are soft and
  recoverable until the trash is cleared; `storage-gateway-fs` is the filesystem implementation),
  `scanner-client` (`io.repsy.libs.scanner`: the `VulnerabilityScanner` and
  `VulnerabilityAdvisoryLookup` SPI, the scan DTOs and the Trivy HTTP client; RPS-2065),
  `proxy` (`io.repsy.libs.proxy`, RPS-2977: the guarded HTTP client and the upstream order of proxy
  repositories, shared with Repsy Cloud),
  `sso` (`io.repsy.libs.sso`, RPS-2929: the IdP protocols of single sign-on, shared with Repsy
  Cloud so a security fix lands once. `oidc.OidcService` (discovery, JWKS with refresh on an unknown
  `kid`, the authorization URL with state, nonce and PKCE S256, the code exchange and the ID token
  checks), `saml.SamlService` (SP metadata, signed HTTP-Redirect `AuthnRequest`, the response checks,
  signature-wrapping safe, on the no-DOCTYPE parser of `saml.OpenSamlUtils`), `saml.SamlMetadataService`
  (IdP metadata import), `saml.SamlKeyService` (SP key and its rotation pair) and the neutral
  `SsoClaims`. Plain classes, no Spring, no persistence: the product makes them beans, maps
  `SsoFailure` to its error codes and gives them an `http.SsoHttpClient`, normally
  `ResolvingSsoHttpClient` with its own SSRF-safe `DnsResolver`. Change it here first, then bump
  Cloud),
  `test-support` (`io.repsy.libs.testsupport`: the `Abstract*Guard` JUnit extensions, `ScanThreadsSettler`,
  `PgpTestKeys` and `StubKeyServers`; only ever a `<scope>test</scope>` dependency, RPS-2067).
- **`repsy-protocols/<format>`** (`maven`, `npm`, `pypi`, `docker`, `cargo`, `golang`, `helm`,
  `nuget`, `ruby`) holds the format's wire-protocol logic that does not depend on Repsy's database:
  the `ProtocolProvider`, abstract handlers and facades, contracts (interfaces) the backend must
  implement, and format parsing and storage utilities. `repsy-protocols/shared` is what all of them
  use (`RepoType`, `Permission`, `Credentials`, bounded upload readers, digest helpers).
- **`repsy-backend/.../server/protocols/<format>`** implements those contracts on top of the
  entities, repositories and services, and is split the same way in each format:
  `protocol/` (concrete handlers, facades, path parser, pre-processors), `shared/`
  (entities, auth, listeners, storage code that the `protocol` and `ui` parts both use) and `ui/`
  (the panel controllers for that format). To add a format, add a module under `repsy-protocols/`, the
  matching package here, an `ArtifactStorageResolver` for scanning if it can be scanned, and a
  `RepoType`.
- **`repsy-backend/.../shared/`** holds what the panel and the protocols share: users and
  authentication, repos, deploy tokens, usage, paging, error handling, security headers and CORS.
- **`server/core`, `server/shared`** hold the cross-protocol server plumbing (URL parsing, auth,
  tokens, usage post-processors).

### Module boundaries

The backend is a Spring Modulith application. Each top-level package with a `package-info.java`
annotated `@ApplicationModule` is a module (`panel.auth`, `panel.profile`, each protocol's
`protocol`, `shared` and `ui`, and so on), and packages marked `Type.OPEN` (`shared`, `server.core`,
`server.shared`, `server.security`, each protocol's `shared`) may be used by any module. Anything
else should not reach into another module's internals. Modules talk through Spring events, for
example an `ArtifactPushedEvent` that starts a vulnerability scan.

`ModularityTest` (RPS-2055, no Docker) enforces this in the build: Spring Modulith's `verify()`
fails on a cycle between modules or on use of another module's internals (the generated OpenAPI
model is excluded), and an ArchUnit rule fails on a package cycle below the modules. The cycles
that predated the rule were a frozen list in the test; it is empty since RPS-2278, so a new cycle
fails the build. Never add an entry: break the cycle with an event, a port interface (a
`contracts` package in the module that owns the need, implemented by the other side) or by moving
the class. A new package that holds protocol
code needs its own `package-info.java` with `@ApplicationModule`, otherwise its classes count as
internals of the parent module.

### Data and storage

- **Metadata** (users, repos, artifacts, versions, tokens, scans) lives in PostgreSQL or embedded
  H2 through Spring Data JPA. Flyway owns the schema, once per dialect (`db/migration/postgresql`,
  `db/migration/h2`); see "Database".
- **Artifact bytes** live behind `StorageStrategy`, namespaced by repo UUID. A publish must write
  its metadata rows and its files as one unit, so a failed one leaves neither behind.
- **Authentication.** The panel uses a JWT access token (`Authorization: Bearer`, from `login` and
  `refreshToken`). Protocol clients authenticate with account credentials or deploy tokens.

### Audit log

- **Every new mutation path records an audit event** (RPS-2845, RPS-2846). A change made through
  the panel (users, tokens, repos and their settings, key stores, policies, scans) calls
  `AuditEventService.record` in the service method that makes the change, inside its transaction,
  so a rolled back change leaves no event. A refused attempt (a failed sign-in) uses
  `recordFailure`, which writes in its own transaction, never throws and is capped per source
  address and minute (`repsy.audit.max-failures-per-minute`).
- The actor is the caller the request authenticated as: `PanelAuthHelper` and
  `ProtocolAuthService` remember it (`AuditCallerUtils.remember`). Outside a request it is
  `system`. The source address is `getRemoteAddr` (behind a proxy, `forward-headers-strategy:
  native`).
- Details go through the allow-list `AuditDetailKeys` and never hold a secret (a password, a
  token, a hash, a key). Action codes are in `AuditActions` and are a contract of the audit API:
  never rename one.
- `AuditCoverageTest` fails a POST, PUT, PATCH or DELETE handler that is in neither its `AUDITED`
  nor its `NOT_AUDITED` list; `NOT_AUDITED` gives the reason and may only shrink.
- **Protocol events** (RPS-2847). `BasicOrBearerAuthPreProcessor` marks every protocol request,
  so its events are on the `PROTOCOL` channel, and `ProtocolAuthService` remembers the deploy
  token, access token or user it accepted. `AuditPostProcessor` records, after a handler that
  succeeded, one `package.version.publish` per version (Maven: the POM only, one per release or
  SNAPSHOT build; Docker: `docker.tag.push` per tag) and the events a protocol facade or handler
  left on the context with `ProtocolAuditUtils.add` (repsy-protocols, codes in
  `ProtocolAuditActions`): npm dist-tags, deprecate and unpublish, Cargo yank, NuGet unlist,
  Ruby yank, Helm delete. A new protocol change of an existing artifact adds its event there.
- **Deletes** are recorded once, by `AuditArtifactListener`, from the `ArtifactVersionDeletedEvent`
  every panel delete and the Maven and Docker protocol deletes publish. A retention or cleanup run
  runs in `AuditCallerUtils.runAsSystem`, so its deletes are skipped there and the run records one
  `retention-run.finish` or `cleanup-run.finish` event with its counts (`RetentionRunTxService.finishRun`).
- **Refused protocol credentials** are counted by `ProtocolAuthFailureAuditService` per client
  address and repo and written as one `auth.protocol-login` event per 10-minute window
  (`details.count`), by `ProtocolAuthFailureFlushTask` and on shutdown. Downloads are not recorded.
- Events are kept `repsy.audit.retention` (env `AUDIT_RETENTION`, default `P365D`; `0` keeps them
  forever) and deleted hourly by `AuditPurgeTask` in `FOR UPDATE SKIP LOCKED` batches. The
  `audit_event` table is left out of `CommittedRowsGuard`; `AuditEventIT` deletes its own rows.
- The log is read through `GET /api/audit-events` and `GET /api/repos/{repoName}/audit-events`
  (paged, filters `q`, `action`, `actorName`, `actorType`, `outcome`, `repoName`, `from`, `to`)
  and their `/export` (`format=csv|json`, streamed, `Cache-Control: no-store`, at most
  `AuditEventExportService.MAX_EVENTS` (100000) events or 400 `exportTooLarge`), ADMIN only
  (RPS-2848). There is no route that creates, changes or deletes an event. The spec's
  `AuditAction` enum lists every code; `AuditActionSpecTest` fails a code of `AuditActions` it
  lacks, so a new action is added to the spec in the same change. A CSV cell that starts with
  `=`, `+`, `-`, `@`, a tab or a carriage return is prefixed with `'`.

### Proxy repositories (RPS-2977)

A Maven, Docker (RPS-2991), npm (RPS-2992), Cargo (RPS-2995), PyPI (RPS-2993), Go (RPS-2994),
Helm (RPS-2996), NuGet (RPS-2997) or Ruby (RPS-2998) repository can answer a file it does not hold
from its upstreams (Maven Central, Docker Hub, npmjs.org, crates.io, pypi.org, proxy.golang.org,
nuget.org, rubygems.org, another registry). The routes, schemas and codes are those of Repsy Cloud.

- **Order of a download:** the repository, then its cache, then the active upstreams by `priority`.
  `MavenProtocolFacade.download` asks `MavenProxyService` only after the repository answered not
  found, so a published artifact is never shadowed.
- **HTTP to an upstream goes through `libs/proxy` only** (`UpstreamClient` over `GuardedHttpClient`):
  it refuses private, loopback, link-local and metadata addresses on every redirect hop, unless
  `PROXY_ALLOWED_HOSTS` names the host. `ProxyHttpClientArchRuleTest` fails a proxy class of the
  backend that builds an `HttpClient`. The library knows no format, Spring or database, so Cloud uses
  it too.
- **An upstream that cannot answer is 502, never 404** (`UpstreamUnavailableException`, answered by
  `ProtocolErrorAdvice` for every format): a client remembers a 404 and would not ask again.
- **The cache lives in the storage of the repository**, under the reserved directory `.proxy-cache`
  (`ProxyCacheConstants`), so the storage plugins, the encryption at rest, a key rotation and the
  delete of a repository cover it with no code of their own. It is not part of `repo.disk_usage`. A
  request whose path names the directory is 404, and no listing shows it: a new way to address the
  files of a repository has to refuse it too.
- **Files that change upstream** (`maven-metadata.xml`, `archetype-catalog.xml`, `-SNAPSHOT` names)
  are asked for again after `PROXY_METADATA_TTL`; the old copy is served while no upstream answers.
  Their checksums are computed from the copy that is served.
- **Docker** (`DockerProxyService`; the registry client, its token flow and the digest check are in
  `repsy-protocols/docker` `shared.proxy`, for Cloud too):
  - The path of an upstream URL is the namespace of its images: `https://ghcr.io/astral-sh` and the
    image `uv` is `ghcr.io/astral-sh/uv`. Docker Hub without a path is `library/`.
  - A manifest or index is served byte for byte, so the client picks the platform.
  - A blob is streamed to the client while it is checked against its digest and copied to an
    `EncryptedTempFile`; it is cached only when it is complete and matches.
  - A tag is asked for again after `PROXY_METADATA_TTL`; content named by a digest never is.
  - The referrers tag of an image (`sha256-<digest>`) that is not cached is 404 when no upstream can
    be asked, not 502: `docker pull` asks for it and would give up an image that is cached (RPS-3000).
  - `HEAD` of a blob and the tag list answer for the repository only: a push skips every blob a
    `HEAD` finds, and its manifest would then name a layer the repository does not hold.
- **npm** (`NpmProxyService`; the registry client is in `repsy-protocols/npm` `shared.proxy`, for
  Cloud too):
  - A package the repository holds is its own with every version: an upstream package of the same
    name is neither mixed with it nor asked for (dependency confusion).
  - The packument is cached as the upstream wrote it and changed when it is served
    (`AbstractNpmStorageService.prepareForServing`): every `dist.tarball` names this registry. The
    abbreviated and the full document are cached apart, and asked for again after
    `PROXY_METADATA_TTL`.
  - A tarball is fetched from the `dist.tarball` of the upstream, checked against `dist.integrity`
    (or `shasum`) while it is streamed, and cached only when it matches; one without a checksum is
    served but not cached. The credentials of an upstream go to its own origin only.
  - Publish, search and `npm audit` never ask an upstream.
- **Cargo** (`CargoProxyService`; the registry client is in `repsy-protocols/cargo` `shared.proxy`, for
  Cloud too):
  - A crate the repository holds is its own with every version, as for npm. Its name is compared as
    everywhere (`CrateUtils.normalizeCrateName`: case, `-` and `_`), but an upstream is asked for the
    spelling of the client: crates.io answers `cfg-if` and not `cfg_if`.
  - The URL of an upstream is that of its sparse index (`https://index.crates.io`), the address below
    which `config.json` is.
  - The index of a crate is served as the upstream wrote it and asked for again after
    `PROXY_METADATA_TTL`. It is cached with the `dl` template of the upstream's `config.json` on a line
    of its own before it. A client gets the `config.json` of this repository, so every download comes
    through it.
  - A `.crate` is checked against `cksum` while it is streamed, and cached only when it matches; one
    without a checksum is served but not cached. It is not counted as a download.
  - `HEAD` of a crate answers from the index (`getCrateLength`) and never opens the file. Publish,
    search, yank and owners never ask an upstream.
- **PyPI** (`PypiProxyService`; the index client is in `repsy-protocols/pypi` `shared.proxy`, for
  Cloud too):
  - A project the repository holds is its own with every release, as for npm.
  - The URL of an upstream is that of the registry (`https://pypi.org`) or of its index
    (`https://pypi.org/simple`). When `<url>/simple/<project>/` is not there and the URL has a path,
    `<url>/<project>/` is asked too (`https://download.pytorch.org/whl/cpu`).
  - The index is read as JSON (PEP 691) or HTML (PEP 503) and cached as `PypiIndexFile` rows with the
    addresses of the upstream; it is asked for again after `PROXY_METADATA_TTL`. A client always gets
    HTML whose links name this repository, with `requires-python`, `yanked` and the PEP 658 metadata
    attributes. The list of all projects (`/simple/`) is that of the repository only.
  - A file, or its `.metadata` file, is found through the index, checked against the hash there while
    it is streamed, and cached only when it matches; one without a hash is served but not cached.
  - `HEAD` of a file answers from the index (`getArchiveFileLength`) and never opens the file.
- **Go** (`GoProxyService`; the module proxy client is in `repsy-protocols/golang` `shared.proxy`, for
  Cloud too). An upstream has to speak the GOPROXY protocol:
  - A module the repository holds is its own with every version, as for npm.
  - `@v/list`, `@latest` and the `.info` of a version query (a branch name, `v1`) are asked for again
    after `PROXY_METADATA_TTL`; the files of a canonical version never are (`GoProxyPath.changing`).
    A path the protocol does not have, such as `/sumdb/`, is not asked for: the go command then asks
    the checksum database itself.
  - The protocol has no checksum for a zip; the go command checks it against `go.sum` and the
    checksum database. So a zip is cached when it starts like one and all of its announced length
    arrived (`UpstreamZipInputStream`); one without a length is served but not cached. Something else than
    a zip, such as a login page, is an upstream that cannot answer.
  - `HEAD` of a zip that is not cached answers from its `.info`, without a length, and never opens the
    zip (`getContentLength`).
- **Helm** (`HelmProxyService`; the repository client is in `repsy-protocols/helm` `shared.proxy`, for
  Cloud too). Classic repositories only (`index.yaml` and `.tgz`); the OCI routes never ask an upstream:
  - The `index.yaml` is that of the repository, then the charts of every upstream by `priority`. A chart
    name belongs to the repository, else to the first upstream that has it, with every version.
  - The index of an upstream is read as a stream of YAML events (`HelmIndexReader`), one chart version in
    memory at a time, and refused when it is over 100 MB, has an alias or breaks off. It is cached as
    gzipped lines (`HelmUpstreamChart`) whose entry is ready to be served: only `urls` is changed, to this
    repository. So a request copies lines and parses no YAML (`HelmMergedIndexInputStream`).
  - It is asked for again after `PROXY_METADATA_TTL`. When the index of one upstream is neither cached nor
    answered, `index.yaml` is 502 as a whole: one without the charts of an upstream would look complete,
    and Helm keeps the copy it has when an update fails. An upstream without an `index.yaml` (404, 401)
    is one that cannot answer, too.
  - A chart is found through the same merged index, never by taking its file name apart. It is checked
    against `digest` while it is streamed and cached under its digest, only when it matches; one without a
    digest is served but not cached. The credentials of an upstream go to its own origin only.
  - A version whose link is `oci://` (the newest ones of Bitnami) stays in the index, or Helm would install
    an older one without a word, but its download is 404.
  - `HEAD` of a chart answers from the index and never opens the archive (`getChartLength`). A classic
    `.prov` file has no route, for a chart of the repository and of an upstream alike.
- **NuGet** (`NuGetProxyService`; the feed client is in `repsy-protocols/nuget` `shared.proxy`, for
  Cloud too). An upstream has to be a v3 feed; v2 (`/api/v2`) is not supported:
  - The URL of an upstream is that of its service index (`https://api.nuget.org/v3/index.json`). One
    that does not end with `.json` is asked for as it is, then `<url>/v3/index.json` and
    `<url>/index.json`, so `https://api.nuget.org` and `https://api.nuget.org/v3` work too. Without a
    service index the upstream cannot answer (502). The service index is cached like metadata, and
    the credentials go to the origin of the URL only, not to other hosts it names.
  - A package the repository holds is its own with every version, as for npm. Another one belongs to
    the first upstream that lists it: `NuGetUpstreamVersions` keeps which one, and the registration
    and the files are read from that one only.
  - The version list, the registration index and its pages are asked for again after
    `PROXY_METADATA_TTL`. The registration is cached as the upstream wrote it, and every link names
    this repository when it is served (`NuGetUpstreamRegistrationUtils`). Pages the upstream keeps
    out of the index stay out of it: `/v3/registration/<id>/page/<number>.json`.
  - A `.nupkg` is checked against the `packageHash` of its catalog entry while it is streamed (two
    small requests before the first download). A feed without one gets the check of a Go zip.
  - `HEAD` of a package answers from the version list (`getNuPackageLength`) and never opens the
    file. The service index is always that of the repository; publish, search and autocomplete never
    ask an upstream. An id or version that is not valid is not asked for (`NuGetUpstreamNames`).
- **Ruby** (`RubyProxyService`, `RubyVersionsProxyService`; the compact index client is in
  `repsy-protocols/ruby` `shared.proxy`, for Cloud too). An upstream has to have a compact index:
  - A gem the repository holds is its own with every version and platform, also when all of them are
    yanked, as for npm.
  - `/versions` lists the gems of the upstreams too, because Bundler never asks for the `/info` of a
    gem that is not in it. The file of each upstream is cached as it is, and joined with the lines of
    the repository while it is served (`RubyVersionsMerger`): that of rubygems.org has 26 MB and is
    never held in memory. The lines of the repository come first, so the file grows at its end only.
    `ETag` is the MD5 of the body (Bundler before 2.5 compares them) and `Repr-Digest` its SHA-256,
    so `Range` and `If-None-Match` work. The first time the file is passed on while it arrives,
    without a digest: rubygems.org needs longer for it than Bundler waits for an answer. After
    `PROXY_METADATA_TTL` only its end is asked for, and checked against the `Repr-Digest` of the
    upstream (`fetchUpdatedVersions`); the whole file is fetched when that does not fit.
  - `/info/<gem>` is served as the upstream wrote it, asked for again after `PROXY_METADATA_TTL`, and
    cached with the URL of its upstream on a line before it, so the files come from there too.
  - Names, versions and platforms can all hold dashes, so the gem of a file is looked up in the index
    (`RubyGemNameUtils.candidatesOf`), the longest name first, up to a name the repository holds.
  - A `.gem` is checked against the `checksum` of the index while it is streamed, and cached only
    when it matches; one without a checksum is served but not cached. A gemspec
    (`quick/Marshal.4.8`), which `gem install` reads, is cached when it inflates to its end.
  - `HEAD` of the repository itself is 200 while the proxy is on, 404 otherwise
    (`requiresCompactIndex`): RubyGems before 3.5 asks it whether there is a compact index, and reads
    `specs.4.8.gz` when there is none, which would hide the upstream from `gem install`.
  - `HEAD` of a file answers from the index. `/names`, `specs.4.8.gz` and its siblings and
    `/api/v1/dependencies` (gone from rubygems.org) list the gems of the repository only, so `gem
    search -r` and `gem outdated` do not see the upstream. Push and yank never ask an upstream.
- `UpstreamClient.firstAnswer`, `DigestCheckingInputStream`, `LengthCheckingInputStream` (all
  `libs/proxy`) and `ProxyCacheService.storeWhileRead` are the building blocks for the next format.
- **A document of an upstream that is read into memory has a limit** (RPS-2999): wrap its content in
  `LimitedInputStream` (`libs/proxy`), which counts after gzip is unpacked, with a size of the format
  well above its largest real document. Above it the upstream cannot answer (502, or the old copy). A
  file that is streamed to the client needs none.
- **An upstream password is write-only** and encrypted with the key id `proxy` (`PROXY_ENCRYPT_KEY`);
  without the key it is refused (400 `proxyEncryptKeyNotConfigured`).
- Clearing the cache answers 202 and runs on the `maintenanceTaskExecutor`.

### Vulnerability scanning

Optional and off by default (`SECURITY_SCANNER=disabled`). `server/security/` defines
`VulnerabilityScanner` with a no-op and a Trivy implementation (the SPI, the DTOs and the Trivy
client are in `libs/scanner-client`; the backend keeps the no-op scanner, which records the outcome
through `VulnerabilityScanTxService`). After a publish,
`ArtifactScanListener` (an `@EventListener` that runs the scan on the `scanTaskExecutor` pool)
resolves the artifact's files
through the format's `ArtifactStorageResolver`, sends them to `repsy-scanner-trivy` (a separate
service with `POST /scan`, guarded by an API key) and `TrivyScanStatusPoller` collects the result.
Findings are stored per repo and surfaced in the panel and in `npm audit`. `npm audit` also asks the
scanner's `POST /advisories` (`VulnerabilityAdvisoryLookup`, RPS-1612) for the name/version pairs the
client sends and merges the answer with the stored findings; any non-200, timeout or failure of that
lookup means "no lookup this time" and the audit is answered from the stored findings.

"The latest scan of an artifact version" is stored, not recomputed (RPS-2115, V0036-V0039):
`vulnerability_scan.superseded_at` is null on the newest scan of a (repo, artifact, version) and
`completed_superseded_at` on its newest `COMPLETED` scan, and `finding_count` holds the number of
findings of a `COMPLETED` scan. `VulnerabilityScanTxService` keeps them right in the transaction
that creates, completes or fails a scan (`VulnerabilityScanRepository#updateSupersededAt` and its
siblings); the entity maps the markers read-only. A new latest-scan query filters on the
markers (partial indexes `ix_vulnerability_scan__latest[_completed]`), never on a correlated
`max(createdAt)` subquery. `VulnerabilityScanLatestQueriesIT` keeps the replaced queries and
compares them with the current ones.

### Frontend

`repsy-frontend/` is an Angular app (standalone components, `src/app/{auth,panel,shared}`). Its API
client is generated from `openapi-spec.yaml` into `src/generated/api` (git-ignored) with `pnpm gen:api`.

### Tests at three levels

`*Test` (unit, no Docker) and `*IT` (Testcontainers, see "Testing") live with the Maven modules;
`e2e/` drives real package-manager clients and the panel UI against a running stack and is where a
protocol is proven against the real tool. It has its own README, runners and `run.sh`.

## Requirements

- Java 25 and Maven 3.9.7+ (enforced by `core-parent`)
- Docker daemon, for integration tests (Testcontainers) and for building images
- Node.js 24.x and pnpm, for `repsy-frontend/`

## Build & verify

Dependency versions, plugin configuration and quality gates come from `repsy-core`, a released version
that Maven downloads from `https://repo.repsy.io/repsy/repsy-maven` (no submodule, no core install; see
"repsy-core version"). Build with:

```bash
mvn verify
```

`mvn verify` runs the integration tests of `repsy-backend` (nearly all the time it takes) in
several test JVMs at once: `it.fork.count` of them, 4 by default. Each JVM starts its own
`postgres:18` container and storage root (see "Testing"), so they never share a database. A JVM
needs about 1.5 GB and one CPU core to itself; set `-Dit.fork.count=` to the number of cores you
can spare, and `-Dit.fork.count=1` to run them one after the other (for example to look for an
order-dependent failure). Do not add `-T` to `mvn verify`: `apache-rat-plugin` 0.18 is not
thread-safe and fails a parallel reactor with a `ConcurrentModificationException` (CI does not use
it either). `-T 1C` is fine for `mvn test`, which does not run RAT.

`mvn verify` (what CI runs) covers unit tests, integration tests, `fmt-maven-plugin`
(Google Java Format), Checkstyle, SpotBugs, Apache RAT and Error Prone. Run
`mvn com.spotify.fmt:fmt-maven-plugin:format` if it reports formatting violations.

Coverage (RPS-2359, RPS-2361, RPS-2368):

- `core-parent`'s JaCoCo gate (80% instruction coverage per module, on the module's own report) runs at
  `verify` in every module (`jacoco.check.phase` in the root `pom.xml`). It leaves out the generated
  OpenAPI models (`io/repsy/os/generated/**`) and `*MapperImpl`. `libs/test-support` opts out with
  `jacoco.check.phase` = `none`. A change that drops a module below 80% fails `Java check - All`:
  add tests, do not lower the bar or add an exclude for code you wrote.
- The `coverage-report` module aggregates every module's data at `verify`
  (`coverage-report/target/site/jacoco-aggregate/`). It is the number that counts, because the backend
  integration tests exercise the protocol modules' abstract handlers, which their own reports show as
  uncovered. SonarCloud reads that report (`sonar.coverage.jacoco.xmlReportPaths`, in `pr-checks.yml`
  and `sonarcloud.yml`). Run the whole `mvn verify` to refresh it: a
  `-pl` build only has the data of the modules it ran.

## Testing

- **Unit tests** are named `*Test` and run in Surefire (`mvn test`). They must not need Docker.
- **Integration tests** are named `*IT` and run in Failsafe (`mvn verify`, or the one-class command
  below). They need a running Docker daemon. Never give an integration test a `*Test` name, or it
  will run in `mvn test`.
- **Faster edit-test loop.** `mvn -T 1C test` runs the unit tests of all modules with no Docker in
  about a minute. For one integration test class:

  ```bash
  mvn verify -T 1C -pl repsy-backend -am -Dit.test=ProfileControllerIT \
    -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
    -Dfmt.skip -Dcheckstyle.skip -Drat.skip
  ```

  It builds the upstream modules without running their tests and takes about 1.5 minutes on a
  24-thread workstation, most of it compiling; add `-o` when nothing has to be downloaded. Separate
  several classes with commas (`-Dit.test='AIT,BIT'`): a `+` matches nothing and still ends in
  `BUILD SUCCESS`, so look for `-- in ...IT` lines. The full `mvn verify` takes about 5 to 6
  minutes there (12 to 13 before RPS-1453).
- Integration tests use Testcontainers with **PostgreSQL 18** (`postgres:18`), wired in through
  `@ServiceConnection`. Keep it on the same major version as the images documented in
  `README.md` and the docs.
- Every `*IT` extends `AbstractIT` and shares that one PostgreSQL container. The
  container is per test JVM: `mvn verify` runs `it.fork.count` JVMs at once (see "Build & verify"),
  each with its own container, storage root and Spring contexts, and Failsafe hands the classes out
  to them one by one. So a class only ever shares a database with the classes of its own JVM, and a
  test must not rely on any other class having run, or not run, in the same JVM. Most tests
  run in a transaction that is rolled back. A class that must commit (an `@Async` listener cannot
  see an open transaction) uses `@Transactional(propagation = Propagation.NOT_SUPPORTED)`, tracks
  the rows it creates and deletes exactly those in an `@AfterEach`. It never empties a table, and
  it measures a baseline instead of asserting the absolute size of a table that other classes
  fill. `DefaultRepoSeedingIT` and the H2 suites own their database and are the exceptions.
- `CommittedRowsGuard` (registered on `AbstractIT`) enforces that. It snapshots the row
  count of every table once the default repos are seeded, and after each class it fails the class
  whose counts differ, naming the class and the tables. It also deletes the `users` and `repo` rows
  the class added, so the next class starts clean and the failure stays with the class that
  caused it. When it fails a class, add the missing cleanup to that class; do not loosen the guard.
- `ContextBudgetIT` caps the number of distinct Spring contexts of the classes that extend
  `AbstractIT` (`ContextCensus` counts them from their annotations, whichever classes a run executes
  and in however many JVMs). A `@MockitoBean`, a `@TestPropertySource` or an `@Import` of its own
  gives a class a context of its own: share the setup of an existing class through a common base class
  instead of raising the cap. `@Nested` groups reuse the context of the class around them
  (`DistinctClassesBootstrapper` on `AbstractIT`).
- The order of the IT classes is deliberately not fixed. The guard makes it irrelevant for leaked
  rows, so don't write a test that only passes because another class ran (or didn't run) before it.
- A BCrypt hash costs about 100 ms of CPU, and hashing per test was about 60% of the CPU of a full
  integration run (RPS-1453). `createUser` and the `*BearerToken()` helpers reuse
  `VALID_PASSWORD_HASH`, the hash of `VALID_PASSWORD` made once per JVM; use it (not
  `PasswordHasher.hash(VALID_PASSWORD)`) whenever a test only needs a user that can log in with the
  known password, and hash on your own only for a different password or a specific work factor, once
  per class in a `private static final` field. `IntegrationTestHashingGuardTest` (a unit test, so
  `mvn test` runs it) fails an integration test or helper that calls `PasswordHasher.hash` per test
  or hashes `VALID_PASSWORD` again, and names the file, the line and the fix; a test that needs a
  fresh hash per call goes in its `ALLOWED` map with the reason (RPS-1471).
  `mvn verify` runs the forked test JVMs with C1 only (`test.jvm.args` in the root `pom.xml`, which
  `core-parent` appends to the Surefire and Failsafe `argLine`): see the comment there, and never set
  the `argLine` property itself.
- **IT tiers (opt-out, RPS-2729).** An `*IT` is untagged by default and then runs everywhere, so a
  forgotten tag costs seconds, never coverage. A slow or low-value class opts out with
  `@Tag("extended")` at class level (a class-level tag covers its `@Nested` groups), with a one-line
  comment above it saying why. The Failsafe property `it.excluded.groups` (empty by default, so a
  plain `mvn verify` and the nightly run everything) lists the tags to leave out, e.g.
  `-Dit.excluded.groups=extended`; only `pr-checks.yml` may pass it (RPS-2734): a pull request runs the
  PR tier (everything untagged), while the nightly, `sonarcloud.yml` and every other build run all
  ITs. The "Pick the integration test tier" step falls back to the full suite when the diff touches an
  `*IT.java`, a test base class, `src/test/resources`, a `pom.xml` or a migration, when the branch is
  `core/*` or `dependabot/maven/*`, when the PR carries the `full-it` label (use it when a change to
  main code is covered only by tagged ITs, or when the Sonar new-code coverage gate complains), or
  when the base cannot be diffed; its step summary names the tier and the reason. `-Dit.test=...` runs honour the
  exclusion too, so run a tagged class with the property empty. Never tag an abstract base (the tag is
  inherited by every subclass) or a guard IT (`OpenApiSpecConsistencyIT`, `EntitySchemaAnnotationIT`,
  `CommittedRowsGuardIT`, `ProtocolRoutePermissionIT`); a class holding a protocol's only
  publish-and-read flow stays untagged. `IntegrationTestTierGuardTest` fails on an unknown `@Tag`
  value and on a protocol package left with no untagged `*IT`.
- Do not declare versions for `org.testcontainers:*` artifacts: they are managed by `core-parent`
  (`testcontainers-bom`). The same goes for any other dependency `repsy-core` already manages,
  so only add a `<version>` for something it does not.
- Spring Boot 4 splits test support into per-technology modules: `@AutoConfigureMockMvc` comes
  from `spring-boot-starter-webmvc-test`, and `@ServiceConnection` from `spring-boot-testcontainers`.

## Code style

- Google Java Style, enforced by `fmt-maven-plugin` and Checkstyle at `verify`.
- Lombok and MapStruct annotation processors are available via `core-parent`.
- New source files need the Apache 2.0 licence header (see any existing file), or RAT fails
  the build.
- Nullability follows JSpecify's package-level convention: every main package has a
  `package-info.java` annotated `@org.jspecify.annotations.NullMarked`; mark exceptions with
  `@Nullable` and don't add `@NonNull` or a class-level `@NullMarked`. NullAway (Error Prone,
  JSpecify mode, `OnlyNullMarked`, ERROR) checks every `@NullMarked` package at compile time and
  fails the build on a finding (RPS-2077, RPS-2151). The root `pom.xml` and
  `repsy-scanner-trivy/pom.xml` restate core-parent's `compilerArgs`, so keep their NullAway flags
  in sync with it. Checkstyle (core's `config/checkstyle.xml`) fails a main package with types but
  no `package-info.java` and a `package-info.java` without `@NullMarked`. The root `lombok.config`
  sets `lombok.addLombokGeneratedAnnotation = true`, so NullAway treats Lombok-generated members
  as unannotated code.
- Spring Data repositories under `@NullMarked` (RPS-2077): Spring Data enforces the nullability of
  the signature. A query that tolerates null (`:x is null or ...`, `coalesce(:x, ...)`,
  `cast(:x as ...)`) needs `@Nullable` on that parameter, or a null argument throws
  `IllegalArgumentException` (the Ruby `findAllByGemId` failure, found in #1088); a method that can
  return null (an aggregate such as `select sum(...)`, a bare entity) must return `Optional` or
  `@Nullable`, or null throws `EmptyResultDataAccessException`. Do this before marking a package
  that holds repositories. `RepositoryNullabilityTest` checks every repository signature, marked or
  not, and names the method and the fix; its `FROZEN` map may only shrink. `NullMarkedRepositoryIT`
  shows the behaviour with a null-marked probe repository.
  The same marking guards the getters of an interface projection (RPS-2077, found by the Docker
  `ImageListItem#getDigest` of an image without tags, which answered 500): a getter that is not
  `@Nullable` and reads a nullable column, a `left join` or an aggregate throws "Return value is
  null but must not be null". Annotate it `@Nullable` before marking the package;
  `ProjectionNullabilityIT` derives the column from the HQL select clause and the Flyway schema
  and fails in the marked packages (it cannot derive native queries, `case`/`coalesce`
  expressions or `select new` DTOs: those need `@Nullable` or a reasoned `FROZEN` entry).
- Frontend: follow the Angular Style Guide and the "JavaScript and TypeScript naming" rules below, and run
  `pnpm lint` in `repsy-frontend/` (and in `e2e/` for the Playwright suite).
- Commit messages: conventional commits, prefixed with the Jira key where there is one
  (for example `RPS-844: ...`).

### Routed protocol method handlers: route properties are the route's

A handler built on `AbstractRoutedProtocolMethodHandler` takes its methods, path test and processor
properties (`HandlerPropertyKeys`: `permission`, `writeOperation`, `skipPreProcessor`,
`requireAuthentication`, ...) from its `HandlerRoute`; the route is the single source of the
authorization properties. A subclass (Repsy Cloud) may only use `additionalProperties()` to:

- **add** a key the route does not define (for example `method`);
- **replace `permission`** with a permission at least as strong (`Permission.isAtLeast`:
  `NONE` < `READ` < `WRITE` < `MANAGE`).

Replacing any other route key, or weakening the permission, makes `getProperties()` throw
`IllegalStateException` (handler class and key in the message) on first use. The result is
resolved once and cached. Do not override `getProperties()` (it is final) and do not make a route
weaker in a subclass: change the route, in the owning repo.

## Java naming

The naming rules of Repsy OS and Repsy Cloud (RPS-2009). They are the target: some existing code still
breaks them, and Jira stories under RPS-2009 migrate it. Do not add new exceptions. Cloud's
`repsy-cloud-server` copies the OS backend classes, so a name changed here is changed in Cloud after the
version bump: rename in this repository first. The same rules are in `repsy-mono`'s `AGENTS.md`; change
them in both repositories together.

### Types

- `PascalCase` with a role suffix: `Controller`, `Service`, `Repository`, `Facade`, `Listener`, `Handler`,
  `Resolver`, `Parser`, `Processor`, `Interceptor`, `Task` (scheduled), `Exception`. Settings are
  `*Properties` (`@ConfigurationProperties`) and `*Config` (`@Configuration`), never `*ConfigProps` or
  `*Configuration`. Static helper classes are `*Utils`, never `*Util`.
- Abbreviations are written as words: `Pgp`, `Url`, `Otp`, `OAuth`, `NuGet`, `Go` (not `PGP`, `URL`, `OTP`,
  `Oauth`, `Nuget`, `Golang`). The `golang` package keeps its name.
- Protocol handlers are `<Format><Operation>ProtocolMethodHandler`, bases are `Abstract<...>`.
- DTO roles: `Info` (detail or response), `Item` (list row), `Form` (request body), `Payload` (wire payload).
  `Request` and `Response` are for calls to and from external HTTP services. No `Dto`, `DTO` or `Model`
  suffix. New DTOs are records.
- MapStruct mappers are `*Mapper`, in a `mappers` package (not `*Converter`).
- No `Impl` suffix at all. A single implementation is a concrete class without an interface. A class that
  implements a library contract (an interface in `repsy-protocols` or the libs, implemented once per
  product) takes the contract's plain name and extends the library `Abstract<Contract>` base (the same-name
  pair rule below). A second implementation of the same thing gets a role name (`NoOp<Name>`,
  `Trivy<Name>`), not `Impl`. The only exception, until the owner decides, is a class that must extend a
  backend base class and so cannot extend a library `Abstract` class: `NpmAuthenticatorImpl` (it extends
  `ProtocolAuthService` and implements three library interfaces).
- **`*TxService`** (and `<Format>ProtocolTxFacade`) is the transactional persistence layer below a service or
  facade. It is the only place for the `Tx` infix; do not add it elsewhere.
- **Library interface and backend class share a name.** Each format splits into a library
  (`io.repsy.protocols.<format>`: `<Format>ProtocolFacade` and `<Format>StorageService` interfaces and the
  service contracts such as `ArtifactService`, `NpmPackageService` or `PypiPackageService`, with `Abstract*`
  bases) and the backend (`io.repsy.os.server.protocols.<format>`: the concrete class of the same simple name).
  The backend class extends the library `Abstract<...>` class, never implements the interface directly, has
  only a constructor, and callers inject the interface. This pattern is deliberate; do not prefix the backend
  classes.
- One simple class name per concept. When two formats need the same word, prefix the format
  (`NpmPackageUtils`, `PypiPackageListItem`). The library/backend pair above is the only allowed repeat.
- The backend side of the scanner contract lives once, in `libs/scanner-client` (`io.repsy.libs.scanner`,
  RPS-2065); OS and Cloud both consume it, so the Trivy client is not copied between the products. The
  wire records keep their names and shape, because the HTTP and JSON contract is pinned by
  `e2e/src/stubs/scanner/contract.ts` and `ScannerWireContractTest`. `repsy-scanner-trivy` is a standalone
  Spring Boot project (own parent, outside the reactor) that depends on `libs/scanner-client` for the wire
  records it shares with the backend (RPS-2170), so its image is built from the repository root
  (`docker build -f repsy-scanner-trivy/Dockerfile .`) and `libs/scanner-client` must be installed before
  `mvn -f repsy-scanner-trivy/pom.xml verify`. Only `ScanJobStatusResponse` and `ScanSubmissionResponse` stay
  there: the service takes any string as a scan id, the backend's record has a UUID.

### Methods and fields

- `get*` returns the value or throws not found. `find*` returns `Optional` or a collection. `fetch*` and
  `tryFetch*` call a remote service. `require*` throws and returns the resource.
- `check*` and `validate*` throw and return nothing. `verify*` is a cryptographic or one-time-code check that
  returns a boolean. `try*` returns whether it happened.
- `create`, `update`, `delete` act on rows (not `remove`); `clear` and `evict` act on caches; `purge` is a
  retention sweep. Boolean methods read as predicates (`is*`, `has*`, `can*`, `exists*`).
- Listener methods are `on<Event>`.
- Fields are `camelCase`. Boolean fields have no `is` prefix. Identifiers are `xxxId` (`repoId`, `tokenId`),
  not `xxxUuid`.
- Config keys are kebab-case under `repsy.<area>.<key>`, bound with `@ConfigurationProperties`; use `@Value`
  only for a single key. Environment variable names (`STORAGE_BASE_PATH` and the others in the configuration reference of the docs) are a
  user contract and are never renamed.
- A column name is the lowercase snake case of its field name; a mapping that differs says why.

### Constants and error codes

- Constants are `UPPER_SNAKE_CASE`, in a `*Constants` class in a `constants` package.
- Error codes (`msgId`, later `code`) are `camelCase` strings and are a client contract: never rename or reuse
  one. Declare a new one in the constants holder, not as an inline literal.
  A code a protocol module or shared backend code emits goes in `ProtocolErrorCodes`
  (`repsy-protocols/shared`), a panel-only one in the backend `ErrorConstants`; the constant is the
  `UPPER_SNAKE_CASE` of its value. Add it to the `ProblemDetail.code` enum in the spec too
  (`OpenApiSpecConsistencyIT` fails on a code the spec lacks) and to `protocol-error-codes.txt` /
  `ErrorConstantsTest`, which pin the wire values (RPS-2017).

### Packages and modules

- Package names are lowercase; an underscore between words is allowed (`go_module`, `pre_processors`,
  `error_handling`) and is not renamed (RPS-2019).
- Layer packages are plural and hold only classes with that role: `services`, `controllers`, `repositories`,
  `dtos`, `entities`, `mappers`, `listeners`, `configs`, `constants`, `utils`, `contracts`. A scheduled task
  is in `tasks`, not `services`.
- A Maven module's directory equals its `artifactId`; its `groupId` equals the root package and has no
  hyphen.

### Tests

- `*Test` is a unit test, `*IT` an integration test (see "Testing"); abstract IT bases are `Abstract*IT`.
- Test method names are a camelCase sentence about the behaviour, with no `should` or `test` prefix and no
  underscores; `@DisplayName` carries the readable sentence.

`NamingArchRuleTest` (`repsy-backend`, RPS-2029) enforces the layer-package suffixes, `*Properties` for
`@ConfigurationProperties` and lowercase package names over the backend and the protocol libraries. Classes that
predate it sit in its freeze lists with a reason; the lists may only shrink, so rename or move a class and delete
its entry, never add one.

## JavaScript and TypeScript naming

The naming rules of the Angular frontends and the Playwright e2e suites of Repsy OS and Repsy Cloud
(RPS-2123). They are the target: some existing code still breaks them, and the Jira stories labelled
`js-naming` migrate it. Do not add new exceptions. Eslint reports the rules as `warn` (`repsy-frontend/eslint.config.js`,
`e2e/eslint.config.js`); the story that migrates a family of names flips its rule to `error`. The same rules
are in `repsy-mono`'s `AGENTS.md`; change them in both repositories together, like the Java section.

Exempt: generated code (`src/generated/**`, `src/api/generated/**`, `src/generated/repsy-e2e/**`), the
generator limitations (`NugetPackagesApi`, `OauthAccountsApi`), `app-root`, wire and contract names
(`baseURL`, `toHaveURL`, `uploadUuid` for `Docker-Upload-UUID`, quoted header and JSON keys, `type=golang`,
`RepoType.GOLANG`, the route slug `golang`), the mustache test packages under `e2e/src/packages/**`, and
all-caps constants.

### Files and folders

- File and folder names are `kebab-case`, and the file name is the kebab-case of the class it holds
  (`go-module-list.component.ts` holds `GoModuleListComponent`). Underscores in the test package directories
  are not renamed.
- Angular files carry exactly one role suffix: `.component`, `.service`, `.routes`, `.guard`, `.pipe`,
  `.directive`, `.interceptor`, `.resolver`, `.spec`. Role folders are plural and hold only that role
  (`services`, `components`, `guards`, `dtos`, `constants`, `utils`).
- No barrel files (`index.ts` that re-export); import from the file that declares the symbol. The generated
  API index is the one allowed import point of generated code, never a deep path under it.

### Types and classes

- `PascalCase`, with the role suffix of the file (`FooComponent`, `FooService`, `FooGuard`). No `I` or `T`
  prefix, and no `Dto`, `Model`, `UI`, `Helper` or `Util` suffix; hand-written DTO types follow the Java
  roles (`Info`, `Item`, `Form`, `Payload`).
- Abbreviations are written as words: `Url`, `Id`, `Ui`, `NuGet`, `Go`, `OAuth` (not `URL`, `ID`, `UI`,
  `Nuget`, `Golang`, `Oauth`). Identifiers are `xxxId`, not `xxxUuid`.
- One simple class name per concept. When two formats need the same word, prefix the format.
- Component selector = `app-` + kebab-case of the class without `Component` (`GoConfigComponent` is
  `app-go-config`). Directive selectors are `app` + camelCase.
- E2e page objects end in `*Section`, `*Page` or `*Modal`; harness clients are `<format>-raw.ts` and
  `<format>-adapter.ts`.

### Methods, fields and variables

- `fetch*` calls the remote API and returns an Observable or Promise; `get*` and `find*` are synchronous
  (`find*` may return `undefined`); `load*` fills component state; `on*` is an event handler.
- Parameters that mirror the API path use the path vocabulary: `repoOwner`, `repoName`, `packageName`,
  `imageName`, `tagName`, `xxxId`.
- Booleans read as predicates (`isLoading`, `hasError`, `canEdit`). Observables end in `$` (`repos$`).
- No `_` or `#` prefixed members, and no explicit `public`: a member is public unless it says `private` or
  `protected`.

### Constants and error codes

- Constants are `UPPER_SNAKE_CASE`, in a `constants` folder. Error codes (`msgId`, later `code`) are a client
  contract: compare against the `ERROR_CODES` constants, never an inline literal, and never rename one.

### Tests

- A test title is a sentence about the behaviour: no `should`, no `Success -` or `Fail -` prefix. Spec files
  are `<name>.spec.ts` next to the code (frontend) or under `tests/<area>/` (e2e).

## Merging to `main`

Two PRs can each pass CI against an older `main`, merge without a textual conflict, and still break
the build together (RPS-901 and RPS-904 did: an unused import failed Checkstyle on `main` and then
on every open PR). There is no merge queue (removed in RPS-1849): a PR merges once its required checks are green, so
rebase or update the branch when another PR has just changed the same area, and watch `main` after a merge.

- Merge a PR with `gh pr merge <n> --auto --squash` (or the "Merge when ready" button): it squashes
  once the required checks are green. `.github/workflows/pr-checks.yml` runs on `pull_request`.
- Required checks in the `protect default` ruleset: `Java check - All`,
  `Node check - All`, `Editorconfig check - All` and `PR title` (`pr-title.yml`). The names match
  repsy-mono. Add a new job to that list when it should gate merges.
- Every PR title reads `RPS-1234: Description`, or `RPS-1, RPS-2: Description` for several
  tickets. `pr-title.yml` checks it; Dependabot PRs are exempt. The squash commit takes the title.
- `gh pr merge --admin` skips the required checks. Org admins keep that bypass as a
  break-glass for a red `main` only. A PR merged that way is not re-verified
  against the other open PRs, so do not use it for routine merges.
- If `main` still goes red, fix it with a PR of its own (as RPS-960 did) rather than folding the
  fix into an unrelated PR.

## Dependabot and code scanning

- SonarCloud (PR analysis in `pr-checks.yml`; `main` is analysed by `sonarcloud.yml` at 10, 12, 14, 16 and 18 o'clock Europe/Amsterdam, not on every merge) is the only code scanner. There is no CodeQL workflow and GitHub code scanning is not configured; do not add them back (RPS-1849).
- `.github/dependabot.yml` checks daily. Minor and patch updates share one PR per update entry (group `minor-and-patch`); a major update gets its own PR. Every entry keeps `open-pull-requests-limit: 3`.
- The same rules apply in `repsy-core` and `repsy-mono`; change them in all three repositories together.


## Red nightly

`sonarcloud.yml` (the scheduled full `mvn verify`) and `e2e-nightly.yml` end with a `notify` job that runs
`.github/scripts/nightly-alert.sh` on a scheduled run (RPS-2728). It never runs on a pull request, a push or a normal manual run:
this repository is public.

- Red run: ONE open issue per workflow, titled `Nightly red: <workflow>` with the label `nightly-red`, gets the run link and the failing
  job names (a new comment for each further red run). It needs no secret. The issue is closed by the first green scheduled run.
- Slack: the same step also posts when the secret `SLACK_WEBHOOK_URL` exists (an organisation secret visible to this repository; the
  value is never in the repo, the step reads it only from its environment). Without it the issue is the only alert.
- Who is told: whoever watches the repository's issues (assignee and subscribers of the `nightly-red` issue) and the Slack channel of the webhook.
- Owner: Repsy. A red nightly is looked at first by the Repsy maintainers.
- Test the alert without waiting for a red night: `gh workflow run sonarcloud.yml -f alert_test=true` (or `e2e-nightly.yml`). The real jobs are
  skipped, a job fails on purpose and the issue is titled `Nightly red (alert test): <workflow>`; close it by hand afterwards. For
  `e2e-nightly.yml` do it outside 01:23-04:00 UTC (the concurrency group queues it behind the nightly).

## Release and the nightlies

The first job of `release.yml` (`nightly-state`, script `.github/scripts/nightly-state.sh`) reads the newest
completed scheduled run on `main` of `sonarcloud.yml` and `e2e-nightly.yml` and writes a table to the run summary:
conclusion, date, run commit, how many commits of the release that run did not cover, and a link. A red nightly, a
nightly with no run, or a last run older than 36 hours (`sonarcloud.yml` runs five times a day, so a few hours is
normal) gives one `::warning::` annotation. An API error is also only a warning; the script fails open.

- Today the gate is `warn`: the job always succeeds and a release is never held. Red nightlies mean the releaser
  looks at the table and decides, and says so in the release note or PR. A flaky red is cleared by re-running the
  nightly (`gh workflow run e2e-nightly.yml`), not by editing the check.
- To hold releases on a red nightly, set the repository variable `NIGHTLY_GATE` to `block` (`gh variable set
  NIGHTLY_GATE --body block`); `warn` or unset restores the warning. `build-and-push` and `build-and-push-scanner`
  need the job, so `block` stops both images and with them the Helm update.
- The check uses the workflow file at the tag, so it exists only for tags cut after it was merged.
- Run it alone, without a release: `gh workflow run nightly-state.yml` (it only reads run data). Locally:
  `GITHUB_REPOSITORY=repsyio/repsy .github/scripts/nightly-state.sh sonarcloud.yml e2e-nightly.yml`.


A release tag also tells `repsyio/repsy-mono` (job `notify-mono`, `repository_dispatch` `os-released` with the tag, sent
with the `repsy-release-bot` App token once both images are pushed). Its `deploy-repsy-os-s3.yml` builds the `repsy-s3`
image for the hosted instance and opens a pull request in `repsyio/repsy-hetzner-apps`; merging that deploys
packages.repsy.io (RPS-2580). If the dispatch was lost, run **Deploy | Repsy OS S3** in repsy-mono by hand with the tag.

## Keeping the pnpm pin up to date

The pnpm version is a literal in `.github/actions/setup-pnpm/action.yml`, the `Dockerfile` and every
`e2e/runners/*.Dockerfile` (`DockerfileTest` keeps them equal). Dependabot cannot track a literal in a
`run:` line, so `.github/workflows/pnpm-bump.yml` runs weekly, rewrites all of them to the newest release
of the pinned major in one commit and opens a PR. Auto-merge is off for this repository, so a person merges
it once the required checks pass. A new major is left to a person.

The PR is opened with a token of the `repsy-release-bot` GitHub App (RPS-2268), because a PR opened with
`GITHUB_TOKEN` triggers no `pull_request` workflows and its required checks would never report. The App
(Contents and Pull requests write, no webhook) is installed on `repsy-core`, `repsy` and `repsy-mono`
only; its ID is the org variable `REPSY_BOT_APP_ID` and its private key the org secret
`REPSY_BOT_APP_PRIVATE_KEY`, both visible to those three repositories. Its PRs skip the PR title check
(`pr-title.yml`). Without the variable the workflow only writes a note to its run summary. Trigger it
once with `gh workflow run pnpm-bump.yml`.

## API guideline

This is the shared contract of the **Repsy OS panel API** and the **Repsy Cloud panel API** (the routes the web
panel calls; the wire protocols of the package formats are not covered). It is the same text as the "API guideline"
section of `repsy-mono`'s `AGENTS.md`, adapted to the single tenant OS: read OS paths without `{repoOwner}`. When a
rule changes, change it in both repositories together. Every API change follows it.

### Principle

- OS is single tenant and Cloud is multi tenant. The OS spec is the reference. A Cloud path is the OS path with
  `{repoOwner}` inserted before `{repoName}` (OS `/api/repos/{repoName}/settings`, Cloud
  `/api/repos/{repoOwner}/{repoName}/settings`). Everything after the repo segment is identical: verbs, parameter
  names, request and response schemas, status codes, error codes.
- Tenant-only features (billing, subscriptions, coupons, custom domains, public profiles, MFA, OAuth, webhooks,
  support) exist only in Cloud; OS has users instead of tenants. Do not port them to OS.
- Breaking changes are allowed if this guideline is followed and every client (the panel frontend, e2e, generated API
  clients) is updated in the same PR.
- Where the spec lives: `repsy-backend/src/main/resources/openapi/openapi-spec.yaml` (OpenAPI 3.1, `Repsy Panel API`,
  hand written). The Cloud spec lives in `repsy-mono`; this repository owns every schema both products share
  (`PagedModel`, `RepoType`, the problem+json error, per-format list items, scan findings). `repsy-core` is also used
  by other projects, so no Repsy API spec or fragment lives in it.

### URL shape

- Repo-generic routes: `/api/repos/{repoName}/...`. Per-format routes: `/api/{format}/{plural}/{repoName}/...`
  (`cargo/crates`, `docker/images`, `go/modules`, `helm/charts`, `mvn/artifacts`, `npm/packages`, `nuget/packages`,
  `pypi/packages`, `ruby/gems`).
- Paths are lowercase kebab-case nouns; verbs go in the HTTP method. An action that is not CRUD is
  `POST .../actions/{kebab-name}` (`deploy-tokens/{tokenId}/actions/rotate`, `users/{userId}/actions/reset-password`).
- **A literal segment never sits at a level where `{repoOwner}` can appear in Cloud**, because a tenant may be named
  like the literal. Put the repo first and the literal after it (`/api/repos/{repoName}/cache/browse`); a literal is
  fine as the first segment after `/api/` and after a complete repo pair (`/settings`, `/deploy-tokens`).
- Path variable names are the same in both APIs and in every format: `{repoName}`, `{packageName}` (the unit that holds
  versions: crate, chart, npm, NuGet or PyPI package, gem), `{imageName}`, `{groupName}` and `{artifactName}` (Maven),
  `{version}`, `{tagName}`, `{digest}`, `{reference}`, `{userId}`, `{tokenId}`, `{scanId}`, `{runId}`, `{keyStoreId}`. Ids are
  always `{xxxId}`, never `{xxxUuid}`.
- **Version sub-resource for every format**: `/{packageName}/versions` (list) and `/{packageName}/versions/{version}`
  (detail, delete).
- The panel API addresses repos and packages by name, not by database id.
- **Scoped npm names, one encoding**: the scope is its own path segment without the `@`, and scoped packages live in
  the scopes tree. Unscoped: `/api/npm/packages/{repoName}/{packageName}[/versions/{version}|/tags]`. Scoped:
  `/api/npm/scopes/{repoName}/{scope}/packages/{packageName}[/versions/{version}|/tags]`. The scope listing is
  `/api/npm/scopes/{repoName}/packages` and `/api/npm/scopes/{repoName}/{scope}/packages`. The npm wire protocol
  (`@scope%2Fname` in the registry URL) is unaffected.
- **Docker names with several segments** (`team/app`) use an `image` query parameter on the nested image routes;
  `{imageName}` stays for single segment names. Encoded slashes are not enabled, because that weakens path traversal
  protection.

### Search, list and detail

- The one search parameter is `q` (case-insensitive contains). Filters that are not free text keep their own names
  (`type`, `severity`, `platform`, `repoNames`, `modulePath`, `path`).
- One list shape, one detail shape and one search shape per format: every list is `GET .../{plural}/{repoName}`
  returning the `PagedModel` of that format's list item; every detail is `GET .../{packageName}`; search is `q` on the
  list, never a separate `/search` route.
- Pagination (enforced by `PagingParameterInterceptor`): `page` zero based, default 0; `size` 1 to 100, default 10;
  `sort=property,direction` repeatable, ties broken by id; anything out of range, or an unknown sort property, is
  `400 validationError`. List responses use `PagedModel` with `page: {size, number, totalElements, totalPages}`. A new
  list must reuse the `Page`, `Size` and `Sort` parameter components (`components/parameters`) and must not invent
  defaults. An unpaged list needs a stated reason.

### Methods and status codes

| Situation | Status | Notes |
| --- | --- | --- |
| Read, update, action that returns a body | 200 | |
| Create that returns the new resource | 201 + `Location` header | `Location` is the detail route of the resource. |
| Delete, or update with nothing to return | 204, no body | 404 if absent, so deletes are not idempotent on purpose. |
| Work accepted and finished later (scan start, data export) | 202 + `Location` of a status resource | |
| Malformed body, failed validation, bad page or sort | 400 | `validationError`, `data` names the parameter. |
| Missing or invalid credentials | 401 | An authenticated caller without permission is 403. Public repos can be read anonymously. |
| Authenticated but not allowed | 403 | |
| No such resource, or a private one the caller may not know exists | 404 | |
| Name already taken, state conflict | 409 | |
| Wrong method | 405 | `methodNotSupported` with an `Allow` header listing the verbs the path maps (RPS-2094); an unmapped path stays 404. |
| Cannot produce the requested media type | 406 | |
| Unsupported request content type | 415 | |
| Body above the multipart limit | 413 | `MaxUploadSizeExceededException`. |
| Too many failed logins | 429 + `Retry-After` | |

`POST /api/auth/logout` is a 204 (RPS-1886): it revokes the refresh token family and has nothing to return. Over quota
(403 with `diskUsageExceeded` or `trafficLimitExceeded`) is a Cloud-only plan feature; OS has no quota.

### Error body

- Failures are `application/problem+json` (RFC 9457): `type` (URI, default `about:blank`), `title`, `status`,
  `detail`, `instance`, plus these extensions: `code`, the stable machine key (today's `msgId`, for example
  `validationError`, `usernameInUse`; codes are never renamed or reused); `errors[]`, per-field failures
  `{field, code, message}`; `traceId`, the unique id of the failure for a bug report (today's `errorCode`, a UUID).
- The success body is the bare resource: `PagedModel` for lists, 201 with `Location` on create, 204 when empty; no
  `RestResponse` envelope on success. Until a format is migrated its success bodies stay as they are.
- The OCI, Maven and other protocol routes keep their own protocol error formats; this section covers the panel API
  only.

### Headers and caching

- Responses that carry a secret send `Cache-Control: no-store` (login and token refresh, deploy token create and
  rotate, `download-token`, user password reset); see `NoStore`.
- ETag and `If-Match` are not used: updates are last write wins. `Idempotency-Key` is not supported: creates answer
  409 on a duplicate name, which is the retry safety net.

## API spec

`repsy-backend/src/main/resources/openapi/openapi-spec.yaml` is the single source of truth for the
panel API. Edit that file for any API change; there is no other copy. Both sides are generated from it:

- Backend DTOs: `openapi-generator-maven-plugin` in `repsy-backend/pom.xml` writes them to
  `target/generated-sources/openapi` during the Maven build.
- Frontend client: `pnpm gen:api` in `repsy-frontend/` writes `src/generated/api`, which is git-ignored.
  Re-run it after the spec changes. The `Dockerfile` runs the same generator.

- **The spec is the single source.** Change the spec first, then the controller, then regenerate the clients; never
  the other way round. Regenerate in the same PR: `pnpm gen:api` in `repsy-frontend/` and `pnpm gen:api` in `e2e/`
  (the e2e harness client). The backend DTOs are generated by the Maven build.
- **Tags (owner decision 2026-10-05, RPS-1897).** A tag is a kebab-case domain noun without the `-controller` suffix,
  and the same area has the same tag in OS and Cloud (`repos`, `deploy-tokens`, `security-scans`, `npm-packages`, ...).
  Every operation has exactly one tag. The allowed set and the old to new table (OS, Cloud panel, Cloud admin) is
  `repsy-backend/src/main/resources/openapi/openapi-tags.json`; `OpenApiSpecConsistencyIT` checks the spec against
  `allowedTags`, and the Cloud IT reuses the file from the classpath. A new tag is added to that file first. The
  generated clients are named from the tag: the Angular classes are `<Tag>Api` (`serviceSuffix=Api` in `pnpm gen:api`,
  so they never clash with a hand-written `*Service`) and the e2e `PanelClient` has one property per tag (`c.repos`,
  `c.securityScans`). Two tags that differ only in a suffix would become one class, so decide one noun per area
  (`security-scans` covers both the cross-repo scan list and the per-artifact scans).
- **Cloud = OS + `{repoOwner}`.** The Cloud spec in `repsy-mono` follows this one. A spec change here needs the matching
  change there (its `OpenApiSpecConsistencyIT` compares the two and lists the known differences); state in the PR
  whether it does and link it.
- **What `OpenApiSpecConsistencyIT` enforces** (`repsy-backend`, Failsafe): every panel route is in the spec and every
  spec operation has a handler; every other controller mapping is in the spec or in `OUTSIDE_THE_PANEL_SPEC` (the
  protocol router, the `/error` page; a stale entry fails the IT); path variable names and declared path and query
  parameters match the handler; the success responses match the handler (a `void` or `ResponseEntity<Void>` handler
  has no content in any 2xx, any other has content in a 2xx and no 204, and a 201, 202 or 204 the handler produces via
  `ResponseEntities.created/accepted/noContent`, `ResponseEntity.*`, `HttpStatus.*` or `@ResponseStatus` is
  declared); security, 401 and 403 documentation, camelCase names, `$ref`s resolve and `ProblemDetail` matches the
  real failure. Each new rule has a test that fails on a planted drift. A status a handler takes from a callee is not
  seen, so that direction of the check is one-way.
- **403 reasons (RPS-2444).** Every operation that documents 403 names why in `x-forbidden-by`: `[role]`,
  `[token-scope]` or `[role, token-scope]`. The 403 is `Forbidden`, `ForbiddenByTokenScope` or
  `ForbiddenByRoleOrTokenScope` to match. `OpenApiSpecConsistencyIT.every403NamesItsReasons` derives the reasons
  from the handlers and requires them. `role` is a MANAGE `@RepoOperation` or an `ADMIN_OPERATIONS` route.
  `token-scope` is every `@RepoOperation` route, and every handler that calls a `PanelAuthHelper` scope check
  (`TOKEN_SCOPE_CHECKS`, read from its bytecode). A new scoped route without its 403 fails the IT. Only a `role`
  403 is one a password USER gets, which is what the role sweeps (`OpenApiOperationRoleSweepIT`, e2e
  `role-sweep.spec.ts`) read. A third reason, `[sso]` (RPS-2933), marks the 403 single sign-on gives a
  password (`ssoRequired`, `ssoAccountSuspended`): `ForbiddenBySso`, or `ForbiddenByRoleOrSso` next to
  `role`; its operations are written out in `SSO_OPERATIONS`. The Cloud copy is in repsy-mono's `AGENTS.md`.
- **Known gap**: `GET /api/usage` documents no 400 (Cloud documents one for its year and month filters, which OS does
  not have: the OS handler takes no parameter that can fail validation, so there is nothing to document here).

### API tag mapping (RPS-1897)

Old springdoc tag to new tag. Several old tags may map to one new tag (one area, one generated class).

#### OS panel spec

| Old tag | New tag |
| --- | --- |
| `auth-controller` | `auth` |
| `cargo-crate-controller` | `cargo-crates` |
| `docker-cleanup-policy-controller` | `docker-cleanup-policy` |
| `docker-image-controller` | `docker-images` |
| `docker-repo-cleanup-controller` | `docker-repo-cleanup` |
| `golang-module-controller` | `go-modules` |
| `helm-chart-controller` | `helm-charts` |
| `key-store-controller` | `maven-key-stores` |
| `maven-artifact-controller` | `maven-artifacts` |
| `maven-group-controller` | `maven-groups` |
| `npm-package-api-controller` | `npm-packages` |
| `npm-scope-api-controller` | `npm-scopes` |
| `nuget-package-controller` | `nuget-packages` |
| `profile-controller` | `profile` |
| `protocol-deploy-token-controller` | `deploy-tokens` |
| `protocol-repo-controller` | `repos` |
| `pypi-package-controller` | `pypi-packages` |
| `repo-collection-controller` | `repos` |
| `ruby-gem-api-controller` | `ruby-gems` |
| `security-scan-controller` | `security-scans` |
| `server-info-controller` | `server-info` |
| `usage-controller` | `usage` |
| `user-controller` | `users` |
| `vulnerability-scan-controller` | `security-scans` |

#### Cloud panel spec

| Old tag | New tag |
| --- | --- |
| `account-controller` | `oauth-accounts` |
| `auth-controller` | `auth` |
| `billing-controller` | `billing` |
| `cargo-crate-controller` | `cargo-crates` |
| `coupon-controller` | `coupons` |
| `custom-domain-controller` | `custom-domains` |
| `data-export-controller` | `data-exports` |
| `data-export-file-controller` | `data-exports` |
| `docker-cleanup-policy-controller` | `docker-cleanup-policy` |
| `docker-image-controller` | `docker-images` |
| `docker-repo-cleanup-controller` | `docker-repo-cleanup` |
| `email-bulletin-controller` | `email-bulletins` |
| `golang-module-controller` | `go-modules` |
| `health-controller` | `logs` |
| `helm-chart-controller` | `helm-charts` |
| `key-store-controller` | `maven-key-stores` |
| `mailjet-webhook-controller` | `mailjet-webhooks` |
| `maven-artifact-controller` | `maven-artifacts` |
| `maven-group-controller` | `maven-groups` |
| `mfa-controller` | `mfa` |
| `npm-package-api-controller` | `npm-packages` |
| `npm-scope-api-controller` | `npm-scopes` |
| `nu-get-package-controller` | `nuget-packages` |
| `nuget-package-controller` | `nuget-packages` |
| `profile-controller` | `profile` |
| `protocol-cache-controller` | `cache` |
| `protocol-deploy-token-controller` | `deploy-tokens` |
| `protocol-proxy-controller` | `proxies` |
| `protocol-repo-controller` | `repos` |
| `protocol-security-controller` | `security-scans` |
| `protocol-user-controller` | `repo-users` |
| `protocol-webhook-controller` | `webhooks` |
| `public-profile-controller` | `public-profiles` |
| `pypi-package-controller` | `pypi-packages` |
| `repo-collection-controller` | `repos` |
| `repo-lookup-controller` | `lookup` |
| `repo-security-summary-controller` | `security-scans` |
| `ruby-gem-api-controller` | `ruby-gems` |
| `security-scan-controller` | `security-scans` |
| `server-info-controller` | `server-info` |
| `stats-controller` | `usage` |
| `stripe-controller` | `stripe` |
| `subscription-plan-controller` | `subscriptions` |
| `support-controller` | `support` |
| `ticket-controller` | `tickets` |
| `usage-controller` | `usage` |
| `vulnerability-scan-controller` | `security-scans` |
| `webhook-controller` | `stripe-webhooks` |

#### Cloud admin spec

| Old tag | New tag |
| --- | --- |
| `admin-tenant-controller` | `tenants` |
| `admin-user-controller` | `admin-stats` |
| `coupon-controller` | `coupons` |
| `custom-domain-controller` | `custom-domains` |
| `data-export-controller` | `data-exports` |
| `docker-cleanup-policy-controller` | `docker-cleanup-policy` |
| `mail-controller` | `emails` |
| `maintenance-controller` | `maintenance` |
| `stats-maintenance-controller` | `maintenance` |
| `subscription-maintenance-controller` | `maintenance` |
| `tenant-controller` | `tenants` |
| `usage-maintenance-controller` | `maintenance` |

## Database

- PostgreSQL 18 is the supported production database; embedded H2 is also supported (see
  the docs).
- Schema is managed by Flyway in `repsy-backend/src/main/resources/db/migration/` (PostgreSQL
  scripts under `postgresql/`), named `V{version}__{description}.sql`. Add a new migration rather
  than editing an existing one.
- Use `postgres:18` in any Dockerfile, compose file, README snippet or test you add.
- **Indexes on a populated table are built `CONCURRENTLY`.** `CREATE INDEX` and `DROP INDEX` on a
  table that already exists use `CONCURRENTLY` and `IF [NOT] EXISTS`, in a file of their own with a
  companion `V{version}__{description}.sql.conf` that holds exactly `executeInTransaction=false`
  (Flyway community runs it; PostgreSQL rejects `CONCURRENTLY` inside a transaction). Never mix a
  `CONCURRENTLY` statement with other DDL or DML in one file: without a transaction a failure
  half-way leaves the earlier statements applied, so each statement is idempotent. A failed build
  leaves an `INVALID` index, so a migration IT asserts `pg_index.indisvalid` of every index it
  creates. A table that the same file creates is empty and needs none of this.
- **A statement that takes an `ACCESS EXCLUSIVE` lock starts with `SET lock_timeout = '5s';`**
  (`ADD COLUMN`, `DROP COLUMN`, `SET NOT NULL`, `ADD CONSTRAINT`, `ALTER COLUMN ... TYPE`), so a
  waiting migration fails fast instead of queueing every query on the table behind it.
- **No table rewrite and no unbounded backfill in one transaction.** `ALTER COLUMN ... TYPE`,
  `VACUUM FULL` and `CLUSTER` rewrite the table; an `UPDATE` without `WHERE` touches every row. Add the
  column in one migration and backfill in id-range batches (`UPDATE ... WHERE id BETWEEN`) in the
  next, or say in the script why the table is small.
- **A deliberate exception is written in the script**, as a line
  `-- migration-check: allow <rule> <reason>` (rules: `indexConcurrently`, `concurrentlyConf`,
  `concurrentlyOnly`, `lockTimeout`, `tableRewrite`, `unbatchedUpdate`, `h2Twin`, `h2Syntax`), so the
  reviewer sees it with the file.
- **A `CONCURRENTLY` migration needs Flyway's PostgreSQL transactional advisory lock off, in every
  place Flyway runs.** With `executeInTransaction=false` Flyway's own session still holds that lock in
  an open transaction (`idle in transaction`), and the `CONCURRENTLY` statement waits for its
  virtual transaction id forever (confirmed with `pg_locks`, RPS-2112). Set
  `spring.flyway.postgresql.transactional-lock=false` in `application.yml` (property
  `flyway.postgresql.transactional.lock`, env `FLYWAY_POSTGRESQL_TRANSACTIONAL_LOCK`); an IT that
  runs Flyway itself with `Flyway.configure` passes
  `.configuration(Map.of("flyway.postgresql.transactional.lock", "false"))`; Helm values need it
  only if they override `spring.flyway`. The root `pom.xml` Apache RAT plugin also needs an exclude
  for `**/db/migration/**/*.sql.conf` (a `.conf` cannot carry a licence header). Neither the setting
  nor the exclude exists yet in OS or Cloud: both come with the RPS-2112 PRs (the first
  `CONCURRENTLY` migration), not with the convention.
- **`MigrationConventionTest` enforces this** (RPS-2119; a plain unit test that reads the scripts, no
  database). It lists the violations of the migrations merged before it existed in
  `EXISTING_VIOLATIONS`; that list may only shrink (a stale entry fails the build) and a new entry is
  never the answer: fix the new migration or add the marker above.
- **Two dialect chains.** Every PostgreSQL migration has an H2 twin of the same version under
  `db/migration/h2/` (or a Java migration of that version in `src/main/java/db/migration/h2/`). The H2
  file is plain DDL: no `CONCURRENTLY`, `lock_timeout`, `.sql.conf`, partial index, `gin`/`gist` or
  `pg_trgm`; an object H2 has no equivalent for (a trigram index) is a comment-only file. A new
  column exists in both (`H2EntitySchemaAnnotationIT`).
- A Docker manifest (`docker_manifest`) is content-addressed: one row per image and `sha256` digest,
  its file at `<repoUuid>/manifests/<digest>` (shared by the images of a repo, deleted only when no row
  of the repo has the digest), and a tag (`docker_tag`) is a pointer to it. A migration that changes
  populated data is tested on legacy data at the previous version: see `DockerManifestMigrationScenario`
  (`V0024DockerContentAddressedManifestsTest` on H2, `DockerManifestMigrationIT` on PostgreSQL, which
  owns its container instead of extending `AbstractIT`).
- A Docker image (`docker_image`) exists while it stores a manifest. A manifest push creates it in the
  same transaction that saves the manifest (`ImageTxService.getOrCreateImage`, an insert that skips an
  existing row), so a push that fails leaves no image behind; what the tags and untagged manifests reach
  is one recursive walk over the index edges, in `UntaggedManifestFinder` and in the recursive CTEs of
  `ImageRepository` and `LayerRepository`, and they must agree (`DockerUntaggedManifestCleanupIT`).
- The image list's `updatedAt` and `tagCount` are stored (RPS-2120, V0042-V0043):
  `docker_image.last_tag_at` and `tag_count`, mapped read-only on `Image`, are recomputed from the tags
  by `ImageRepository#refreshTagStats` inside `ImageTxService#refreshImageSize`, which every tag write
  path calls (push, tag delete, manifest delete, cleanup policy). A new path that adds or removes tags
  must call it; the list query never recounts tags.
- Hibernate does not validate the entity mappings (`ddl-auto: none`), so
  `EntitySchemaAnnotationIT` and `H2EntitySchemaAnnotationIT` compare every entity of the
  metamodel with `information_schema` (`EntityColumnSchemaChecks`). A new entity or column is
  checked without being listed. A `varchar` column carries exactly its `length` (in H2 at most its
  length); a column that is `NOT NULL` says `nullable = false` (an id or a primitive needs no
  declaration) and one that allows null never does.
- One convention for an unbounded (`text`) `String` column: `@Column(name = "...",
  columnDefinition = "text")`, with no `length`. Do not use `columnDefinition = "clob"` (that is
  only what H2 makes of it) and do not add `@Lob`: it has no place in a mapping that only documents
  the schema and it changes how Hibernate binds the value. The guard enforces this. A column that
  is `text` in PostgreSQL but `varchar(n)` in H2 is listed in `EntityColumnSchemaChecks`
  (`H2_BOUNDED_TEXT`), so that difference is recorded rather than discovered by an insert.

## repsy-core version

The root `pom.xml` takes a **released** `repsy-core` (RPS-2265, see its `AGENTS.md` "Releases"): the version
is the parent `io.repsy.core:core-parent` and, once more, `repsy-core.version`, which the `core-bom` import
uses for every `io.repsy.core` dependency (the modules declare those without a version).
`CoreVersionPinTest` fails when the two differ or when the version is not a release. Bump both together,
nothing else, as a deliberate change of its own, after the release exists on `repo.repsy.io`. No
`-SNAPSHOT` of `repsy-core` is used here.

The bump is automatic (RPS-2269). The **Release | Core** workflow of `repsy-core` sends `core-released` to
this repository with the `repsy-release-bot` App token; `.github/workflows/core-bump.yml` checks the tag and
the POMs, moves both versions and `config/checkstyle.xml`, proves the parent resolves
(`mvn -N -U validate`) and opens `Bump repsy-core to X.Y.Z` from `core/X.Y.Z`, closing older `core/*` pull
requests. A person merges it; `core-bump-merged.yml` then sends `os-core-released` (version and merge commit)
to `repsy-mono`, which opens its own bump. If the dispatch was lost, run **Bump | repsy-core** by hand with
the version. Dependabot ignores `io.repsy.core:*`.

- The `<repositories>` entry for `repsy-maven` in the root `pom.xml` (and in `repsy-scanner-trivy/pom.xml`)
  is what lets Maven find the parent: Maven reads it before it resolves the parent, so no `settings.xml`
  is needed. The repository is public; there is no credential.
- Docker builds (`Dockerfile`, `repsy-scanner-trivy/Dockerfile`) no longer build core: they resolve it
  from the same repository, so they need network access to `repo.repsy.io`.
- `config/checkstyle.xml` is a copy of `repsy-core`'s file at the pinned release, at the default
  location of `checkstyle.config.location`. When you bump the version, diff it against the same file in
  the new `repsy-core` tag and take the changes.
- A `io.repsy.core:*:1.0.0` that you installed locally from an older `repsy-core` checkout shadows the
  release (Maven prefers a local release to the remote) and breaks the build with errors that look
  unrelated, such as a missing `spring-modulith` version. Delete `~/.m2/repository/io/repsy/core/*/1.0.0`,
  or build once with `-Dmaven.repo.local=<empty dir>` to see what CI sees.
- For work on both repositories at once, install your `repsy-core` change locally
  (`mvn install -f ../repsy-core/pom.xml -DskipTests`) under a version of your own, such as
  `1.1.0-SNAPSHOT`, and point both version places at it in your working copy only; never commit that.
  `repsy-mono` still vendors this repository as the `repsy/repsy-os` submodule (RPS-2266).
