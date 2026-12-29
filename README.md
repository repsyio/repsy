<a href="https://repsy.io" target="_blank"><img src="./repsy-frontend/src/assets/images/repsy.png" alt="Repsy Logo" width="200"/></a>
# Repsy: The Open Source Universal Package Repository

**Repsy** is an open-source, universal package repository that makes it easy to host, manage, and distribute your packages across multiple ecosystems — all in one place. With support for popular formats including Golang, Cargo (Rust), Docker, Maven, NPM, PyPI, and more, Repsy helps streamline your development workflows and supports teams of any size.
## Table of Contents

- [Features](#features)
- [Quick Start](#quick-start)
- [HTTPS / SSL](#https--ssl)
- [Vulnerability Scanning](#vulnerability-scanning)
- [Installation](#installation)
    - [Using Docker (H2 - Embedded)](#option-1-docker-with-h2-embedded-database)
    - [Using Docker (PostgreSQL)](#option-2-docker-with-postgresql)
    - [Using Docker Compose (PostgreSQL)](#option-3-docker-compose-with-postgresql)
    - [Manual Installation](#manual-installation)
- [Backward incompatible changes in this release](#backward-incompatible-changes-in-this-release)
- [Upgrading](#upgrading)
- [Configuration](#configuration)
- [Content Security Policy](#content-security-policy)
- [Cross-Origin Requests (CORS)](#cross-origin-requests-cors)
- [Security headers](#security-headers)
- [Usage](#usage)
- [Reverse Proxy](#reverse-proxy)
- [Troubleshooting](#troubleshooting)
- [Development](#development)
- [License](#license)

## Features

- **Repository Management**: Create, manage, and organize repositories
- **Multi-Protocol Support**: Golang, Cargo (Rust), Maven, npm, PyPI, Docker registries
- **User Authentication**: Secure JWT-based authentication
- **Deploy Tokens**: Secure token-based deployment mechanism
- **Real-time Dashboard**: Monitor repository activity
- **RESTful API**: Comprehensive REST API
- **Database Support**: H2 (embedded) and PostgreSQL
- **Docker Ready**: Complete containerization support
- **Vulnerability Scanning**: Vulnerability scanning (Maven, npm, PyPI, Docker) via an optional Trivy-based scanner service.

## Quick Start

The fastest way to get Repsy up and running (uses embedded H2 database — no external dependencies):

```bash
docker run -d \
  --name repsy \
  -p 8080:8080 \
  -p 9090:9090 \
  repo.repsy.io/repsy/os/repsy:latest
```

Access the application:
- **Backend API & Frontend (Web UI)**: http://localhost:8080
- **Repository Operations**: http://localhost:9090

**Default Admin Credentials:**
- Username: `admin`
- Password: since `ADMIN_INITIAL_PASSWORD` is not set, a random password is generated on first startup. Retrieve it from the logs:
  ```bash
  docker logs repsy | grep "password"
  ```

> **Note:** In the image, the H2 database (`/app/data/repsy`) and the artifact files (`STORAGE_BASE_PATH`, default `/app/data/storage`) both live under `/app/data`, so one volume keeps both. The command above has no volume: everything is lost when the container is removed. Add `-v repsy-data:/app/data` to keep it (see [Option 1](#option-1-docker-with-h2-embedded-database)).

## HTTPS / SSL

Repsy OS supports optional, per-port HTTPS. HTTP ports (8080, 9090) remain open at all times — SSL adds new ports alongside them and does not replace them.

### Generating a self-signed certificate

```bash
keytool -genkeypair \
  -alias repsy \
  -keyalg RSA \
  -keysize 2048 \
  -storetype PKCS12 \
  -keystore keystore.p12 \
  -validity 365 \
  -storepass changeit \
  -keypass changeit \
  -dname "CN=localhost, O=Repsy" \
  -ext "SAN=DNS:localhost,IP:127.0.0.1"
```

### Environment variables

| Variable | Description | Default |
|---|---|---|
| `API_SSL_ENABLED` | Enable HTTPS for the API port | `false` |
| `API_SSL_PORT` | HTTPS port for the API | `8443` |
| `API_SSL_KEY_STORE_PATH` | Path to keystore file (e.g. `file:/app/certs/api.p12`) | — |
| `API_SSL_KEY_STORE_PASSWORD` | Keystore password | — |
| `API_SSL_KEY_STORE_TYPE` | Keystore type | `PKCS12` |
| `API_SSL_KEY_ALIAS` | Key alias inside the keystore | `repsy` |
| `REPO_SSL_ENABLED` | Enable HTTPS for the repo port | `false` |
| `REPO_SSL_PORT` | HTTPS port for the repo | `9443` |
| `REPO_SSL_KEY_STORE_PATH` | Path to keystore file (e.g. `file:/app/certs/repo.p12`) | — |
| `REPO_SSL_KEY_STORE_PASSWORD` | Keystore password | — |
| `REPO_SSL_KEY_STORE_TYPE` | Keystore type | `PKCS12` |
| `REPO_SSL_KEY_ALIAS` | Key alias inside the keystore | `repsy` |

### Docker run example

```bash
docker run \
  -v /host/certs/keystore.p12:/app/certs/keystore.p12 \
  -e API_SSL_ENABLED=true \
  -e API_SSL_KEY_STORE_PATH=file:/app/certs/keystore.p12 \
  -e API_SSL_KEY_STORE_PASSWORD=changeit \
  -e REPO_SSL_ENABLED=true \
  -e REPO_SSL_KEY_STORE_PATH=file:/app/certs/keystore.p12 \
  -e REPO_SSL_KEY_STORE_PASSWORD=changeit \
  -p 8080:8080 -p 8443:8443 -p 9090:9090 -p 9443:9443 \
  repsy-os:latest
```

### File permission note

> Mounted keystore files must be readable by the container user.
> On the host, ensure the file has at least mode `644`:
> ```bash
> chmod 644 /host/certs/keystore.p12
> ```

### Production note

> For production deployments, use a CA-signed certificate instead of a self-signed one.
> Self-signed certificates will cause `x509: certificate signed by unknown authority` errors
> in clients unless the certificate is explicitly trusted.

## Vulnerability Scanning

Repsy can scan pushed artifacts (Maven, npm, PyPI, Docker) for known vulnerabilities using a separate `repsy-scanner-trivy` service. This is **disabled by default** (`SECURITY_SCANNER=disabled`) and adds no dependency to a plain install. To enable it, run the `repsy-scanner-trivy` service (see [Option 3](#option-3-docker-compose-with-postgresql) and [`repsy-scanner-trivy/README.md`](./repsy-scanner-trivy/README.md)) and set `SECURITY_SCANNER=enabled` along with the `TRIVY_*`/`DOCKER_INTERNAL_REGISTRY_BASE_URL` variables in [Environment Variables](#environment-variables).

The scanner is published with every release as `repo.repsy.io/repsy/os/repsy-scanner-trivy`, under the same tags as the application image (`repo.repsy.io/repsy/os/repsy`): a release tag without the leading `v` (for example `26.10.0`) and `latest`. Run the application and the scanner of the **same release**: the HTTP contract between them (`POST /scan`, `GET /scan/{scanId}`, the `X-Scanner-Api-Key` header) is not versioned, so a mixed pair is not supported. [`examples/docker-compose.scanner.yml`](./examples/docker-compose.scanner.yml) is a complete Compose example (PostgreSQL, Repsy, the scanner and the `trivy-cache` volume) that pins both images with one `REPSY_VERSION`.

Each repository has a security scan setting that controls whether newly pushed versions are scanned automatically. It does not block manual scans: a version can always be scanned on demand from the panel or with `POST /api/repos/{repoName}/artifacts/{artifactName}/versions/{version}/scan` (a scoped npm package: `POST /api/repos/{repoName}/scopes/{scope}/artifacts/{artifactName}/versions/{version}/scan`; both answer 202 with a `Location` of the scan status resource), even when the repository's setting is off.

### What a scan covers

A scan covers **what the artifact contains**, not what it declares. For Maven, npm and PyPI the scanner unpacks the stored file and runs `trivy rootfs` on it. `rootfs` reads installed packages (a `node_modules` directory, jars, a Python `.dist-info`); it does not read lock files and does not resolve declared dependencies. So:

| Format | What is scanned | What is not |
| --- | --- | --- |
| npm | the tarball: the package's own metadata (`package/package.json`) and packages bundled in it (`node_modules/*/package.json`) | the package's declared `dependencies`, `devDependencies` and `peerDependencies`, and any `package-lock.json` or `yarn.lock` in the tarball |
| Maven | the main file of the version (a jar, or a war, ear or rar for that packaging), including the jars nested in it | the dependencies declared in the POM: a thin jar is scanned as itself only |
| PyPI | the sdist (`.tar.gz`) if the release has one, otherwise the first matching file, such as a wheel; the package's own metadata | the `Requires-Dist` dependencies |
| Docker | the whole image, which the scanner pulls from Repsy by reference | |

A package that declares vulnerable dependencies without bundling them is therefore reported as having no findings, and a clean scan does not mean the dependency tree is clean. Scans use the Trivy vulnerability database the scanner holds locally, and only the four formats above are scanned.

### Auditing npm packages

`npm audit`, `pnpm audit`, `yarn npm audit` and `bun audit` work against a Repsy npm repository. They report the vulnerabilities of the package versions they ask about, from two sources that are merged: what the scanner's vulnerability database knows about **those exact package name and version pairs** (a lookup made when the audit runs, whether or not Repsy ever stored or scanned the version), and the findings of the scans of **that repository** (the latest completed scan of each version). A vulnerability that both report is listed once, as the stored finding. With the repository's security scan setting off (the scanner is disabled, or scanning is turned off for that repository, even if an earlier scan left findings) they report none and exit with 0, and Repsy does not ask the scanner. Repsy reports as vulnerable only the versions the audit asks about, one by one, never a range such as `<1.2.3`, so it never flags a version the audit did not name.

The lookup asks the scanner's local Trivy database, so it closes the gaps a scan leaves: a version that was never scanned or was scanned before the database learned of the advisory, and a version that is not stored in the repository at all (the pairs an audit sends are all looked up). A private package whose name equals a public one gets the public package's advisories, as it would on npmjs.org. The stored findings still count: a scan reports the vulnerabilities of a package's own metadata (its `package.json` and any bundled dependencies in `node_modules/`), and does **not** resolve declared dependencies from ranges in `package.json`. The lookup is best-effort and never fails an audit: while the scanner runs a scan (it holds its database for the run, so it answers `503`, and a scan of a large Docker image can take a while), for the few seconds it swaps its database after a refresh, before it has downloaded a database, when it is slow (longer than `TRIVY_REQUEST_TIMEOUT_SECONDS`, any other non-`200` answer included) or unreachable, or when `TRIVY_ADVISORY_LOOKUP_MAX_CONCURRENCY` audits are already waiting on it, the audit is answered from the stored findings only and the reason is logged as a warning. So an empty audit does not always mean a dependency is safe, and two audits a moment apart can report different findings when the second finds the scanner busy. More than 20,000 name and version pairs are looked up in requests of 20,000, at most five of them; pairs the scanner would refuse (a name that is not an npm package name, a text that is too long) are left out. Stored findings are frozen at the time of the scan (a rescan refreshes them); the lookup reads the scanner's current database, which the scanner refreshes on a schedule. The Repsy panel shows no dependency graph or transitive view of a library. An audit request is limited to 8 MiB (inflated) and 20,000 packages. `yarn audit` (Yarn 1) always queries `registry.yarnpkg.com` and never reaches Repsy. `npm whoami`, `npm ping` and `npm search` are answered as well: `whoami` needs credentials even on a public repository, and `search` looks only at the packages of the repository in the URL. `search` understands the `scope:`, `keywords:`, `author:`, `maintainer:`, `is:`/`not:` (`deprecated`, `unstable`, `insecure`) and `boost-exact:` qualifiers, `size` (0 to 250) and `from`; a text of qualifiers Repsy cannot filter on matches no package, and a `size` or `from` that is not a whole number of 0 or more is answered with 400. `npm logout` and `pnpm logout` revoke the token of an `npm login` (`DELETE /-/user/token/<token>`, `200 {"ok": true}`) so that it is refused from then on; the secret of a deploy token is refused (403 `deployTokenNotRevocable`, with an `error` text that says so), because a deploy token is managed in the web UI and revoking it would take it away from every CI job that shares it. So a CI job that authenticates with a deploy token should not run `npm logout` (or should ignore its exit code): `npm` exits non-zero (`E403`, and prints the text) and keeps the token in `.npmrc`, `pnpm` exits non-zero (`ERR_PNPM_LOGOUT_FAILED`), and revoking the deploy token is done in the web UI. With Basic `_auth` (`username:password` in `.npmrc`) there is no token to revoke: `npm logout` stops with `ENEEDAUTH` and `pnpm logout` with `ERR_PNPM_NOT_LOGGED_IN`, both before they call the registry.

## Installation

### Option 1: Docker with H2 (Embedded Database)

No external database required. Suitable for evaluation and development.

```bash
docker run -d \
  --name repsy \
  -p 8080:8080 \
  -p 9090:9090 \
  -e ADMIN_INITIAL_PASSWORD=YourSecurePassword123 \
  -v repsy-data:/app/data \
  repo.repsy.io/repsy/os/repsy:latest
```

> The `-v repsy-data:/app/data` flag persists the H2 database and the artifact files (`/app/data/storage`) across container recreation. Without a volume both are lost when the container is removed.

### Option 2: Docker with PostgreSQL

```bash
# 1. Create a shared network
docker network create repsy-network

# 2. Start PostgreSQL
docker run -d \
  --name repsy-postgres \
  --network repsy-network \
  -e POSTGRES_DB=repsy \
  -e POSTGRES_USER=repsy \
  -e POSTGRES_PASSWORD=repsy123 \
  -v repsy-pgdata:/var/lib/postgresql \
  -p 5432:5432 \
  postgres:18

# 3. Start Repsy
docker run -d \
  --name repsy \
  --network repsy-network \
  -p 8080:8080 \
  -p 9090:9090 \
  -e DB_URL=jdbc:postgresql://repsy-postgres:5432/repsy \
  -e DB_USERNAME=repsy \
  -e DB_PASSWORD=repsy123 \
  -e ADMIN_INITIAL_PASSWORD=YourSecurePassword123 \
  -v repsy-data:/app/data \
  repo.repsy.io/repsy/os/repsy:latest
```

> Two volumes keep this install across container recreation: `repsy-data` for the artifact files (`/app/data/storage`) and `repsy-pgdata` for the database. Mount PostgreSQL 18's volume at `/var/lib/postgresql`: it keeps its data in a versioned directory below that path, so a volume at `/var/lib/postgresql/data` does not persist it.

### Option 3: Docker Compose with PostgreSQL

```yaml
services:
  postgres:
    container_name: repsy-postgres
    hostname: repsy-postgres
    image: postgres:18
    environment:
      - POSTGRES_DB=repsy
      - POSTGRES_USER=repsy
      - POSTGRES_PASSWORD=repsy123
    volumes:
      - repsy-pgdata:/var/lib/postgresql
    ports:
      - "5432:5432"
    networks:
      - repsy-network

  repsy:
    container_name: repsy
    image: repo.repsy.io/repsy/os/repsy:latest
    depends_on:
      - postgres
    ports:
      - "8080:8080"
      - "9090:9090"
    environment:
      - DB_URL=jdbc:postgresql://repsy-postgres:5432/repsy
      - DB_USERNAME=repsy
      - DB_PASSWORD=repsy123
      - ADMIN_INITIAL_PASSWORD=YourSecurePassword123
    volumes:
      - repsy-data:/app/data
    networks:
      - repsy-network

networks:
  repsy-network:
    driver: bridge

volumes:
  repsy-data:
  repsy-pgdata:
```

#### Adding vulnerability scanning to the stack

To enable vulnerability scanning, add the following service to your docker-compose.yml (a complete file is [`examples/docker-compose.scanner.yml`](./examples/docker-compose.scanner.yml)). Use the same tag as your `repsy` service instead of `latest` when you pin a release:

```yaml
  repsy-scanner-trivy:
    container_name: repsy-scanner-trivy
    hostname: repsy-scanner-trivy
    image: repo.repsy.io/repsy/os/repsy-scanner-trivy:latest
    environment:
      - SCANNER_API_KEY=${TRIVY_SCANNER_API_KEY:?set TRIVY_SCANNER_API_KEY to a shared secret}
    ports:
      - "8090:8090"
    extra_hosts:
      - "host.docker.internal:host-gateway"
    volumes:
      - trivy-cache:/home/appuser/.cache/trivy
    healthcheck:
      test: ["CMD", "wget", "-q", "-O-", "http://localhost:8090/health"]
      interval: 30s
      timeout: 5s
      start_period: 10s
      retries: 3
    networks:
      - repsy-network

volumes:
  trivy-cache:
```

This supports two topologies:

- **(a) Full compose** — every service (`postgres`, `repsy`, `repsy-scanner-trivy`) runs
  in the compose stack. The `repsy` service's environment gets `SECURITY_SCANNER=enabled`,
  `TRIVY_SCANNER_BASE_URL=http://repsy-scanner-trivy:8090`, and
  `DOCKER_INTERNAL_REGISTRY_BASE_URL=http://repsy:9090` (service-name-based DNS resolution
  on `repsy-network`).
- **(b) Hybrid (backend on host)** — the common day-to-day dev setup: `repsy-backend`
  runs from the IDE / `mvn spring-boot:run` directly on the host, and only `postgres` +
  `repsy-scanner-trivy` run in the compose stack. The host-run backend needs its own env
  vars set directly, pointing at the stack's published ports:
  `DB_URL=jdbc:postgresql://localhost:5432/repsy`, `SECURITY_SCANNER=enabled`,
  `TRIVY_SCANNER_BASE_URL=http://localhost:8090`, `TRIVY_SCANNER_API_KEY=<same value as
  the compose stack's TRIVY_SCANNER_API_KEY>`, and
  `DOCKER_INTERNAL_REGISTRY_BASE_URL=http://host.docker.internal:9090` (this last one only
  resolves from inside `repsy-scanner-trivy` because of the `extra_hosts` entry above —
  without it, Linux Docker does not auto-map `host.docker.internal` the way Docker Desktop
  does on macOS/Windows).

See [`repsy-scanner-trivy/README.md`](./repsy-scanner-trivy/README.md) for scanner service
details (standalone build/run instructions, its own environment variables, and API usage).

### Manual Installation

**Prerequisites:**
- **Java**: JDK 25
- **Spring Boot**: 4.0.5
- **PostgreSQL**: 18 (unless you pass `DB_URL` for the embedded H2 database, see step 3)
- **Angular**: 21
- **Maven**: 3.9.7 or higher
- **Node.js** 24.x (>=24.0.0 <25.0.0)

```bash
# 1. Build the backend
mvn clean install -DskipTests

# 2. Install frontend dependencies
cd repsy-frontend
pnpm install
cd ..

# 3. Run against PostgreSQL (see prerequisites above), or set DB_URL for a zero-dependency
#    embedded H2 database instead, e.g.:
#    DB_URL='jdbc:h2:file:/tmp/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1' \
#      mvn spring-boot:run
cd repsy-backend
mvn spring-boot:run
```

Access at:
- **Frontend (Web UI)**: http://localhost:4200
- **Backend API**: http://localhost:8080
- **Repository Operations**: http://localhost:9090

## Backward incompatible changes in this release

This is the first release after `v26.08.4`. Read this section before you upgrade: some steps have to be done
**before** the new version starts for the first time.

### Before you upgrade

- **Back up the database and the storage directory. There is no downgrade.** The upgrade runs database
  migrations V0012 to V0031 that cannot be undone (they drop `repo.searchable` and restructure the Docker manifest
  tables) and renames stored Docker manifest files. `v26.08.4` cannot run on the migrated data: to go
  back, restore the backup. (RPS-1216, RPS-1427)
- **Passwords keep working.** `v26.08.4` stores passwords with a salted SHA-256 hash. Repsy still verifies such a
  hash and replaces it with a BCrypt hash the first time its owner signs in (panel, or a package client with a
  username and password), so nobody has to reset a password and no client needs a new one. An account keeps its
  SHA-256 hash, and its `users.salt` value, until that first sign-in. A later release will retire this legacy check
  and announce how, so sign in once with every account you still need before you move to it. (RPS-1615)
- **Embedded H2 in `v26.08.4` and earlier stops accepting writes after about 30 minutes; this release fixes it.**
  See [Embedded H2 stops accepting writes (releases up to `v26.08.4`)](#embedded-h2-stops-accepting-writes-releases-up-to-v26084-rps-1676)
  for who is affected and the workaround for an image you cannot replace yet. (RPS-1652, RPS-1676)
- **On the embedded H2 database, remove `;DB_CLOSE_ON_EXIT=FALSE` from `DB_URL` and give the container a stop grace period of 60 seconds or more.** With the option a restart loses recent changes. See "Embedded H2 loses recent changes when Repsy stops" under [Upgrading](#upgrading). (RPS-1857)
- **`DB_HOST`, `DB_PORT` and `DB_DATABASE` are no longer read.** Only `DB_URL` selects the database, and the Docker
  image now defaults it to an embedded H2 file. An installation that set only those three variables starts on a new,
  empty H2 database (the PostgreSQL data is untouched; a `WARN` is logged). Set
  `DB_URL=jdbc:postgresql://<host>:<port>/<database>` (with `DB_USERNAME` and `DB_PASSWORD`). (RPS-1173, RPS-1423)
- **Artifact files in the Docker image moved to `/app/data/storage`.** Earlier images kept them in
  `/home/appuser/.repsy`, inside the container and not on the `/app/data` volume, unless you set
  `STORAGE_BASE_PATH` or mounted that directory. If you did neither, copy the files out of the old container
  **before** you replace it (`docker cp repsy:/home/appuser/.repsy/. ./repsy-storage`) and put them into
  `/app/data/storage` on the volume; replacing the container loses them. If you mount `/home/appuser/.repsy`, the new
  image keeps using it (and logs a `WARN`) until you move the files or set `STORAGE_BASE_PATH` explicitly.
  (RPS-1401)
- **Deleted items are now removed for good after 7 days, starting 15 minutes after the upgrade.** A deleted
  repository, package or version is moved to a `trash/` directory, which nothing emptied until now. A daily job now
  deletes trash older than `TRASH_RETENTION` (default `P7D`), and its first run deletes everything that has piled up.
  To keep the trash, set `TRASH_CLEANUP_ENABLED=false` or a longer `TRASH_RETENTION` (for example `P90D`) before the
  first start. (RPS-1096)

### Permissions

- **Only `ADMIN` users can create repositories** (panel and API); a `USER` gets `403`. (RPS-891, RPS-1268)
- **Removing stored files over the wire needs an `ADMIN` account:** Helm `DELETE /api/charts/<name>/<version>` and
  `npm unpublish`. A deploy token, read-write or read-only, is refused (`401`) for every such manage operation in every
  format. `npm deprecate`, `npm dist-tag`, `cargo yank`, NuGet unlist/relist and `gem yank` still need only write
  access (and `gem yank` no longer needs `ADMIN`). (RPS-1424, RPS-1317)
- **HTTP Basic realm renamed to `Repsy`** (was `Repsy Managed Repository`, `Repsy Managed Registry` or
  `Repsy Go Module Proxy`). Apache Ivy and sbt, which look credentials up by realm, need `realm="Repsy"` in
  `ivysettings.xml` or `Credentials("Repsy", host, user, password)`. (RPS-1372)
- **A credential in the `?token=` query parameter is no longer accepted** on the repository port. Send it in the
  `Authorization` header. (RPS-1044)
- **Panel tokens and package-client tokens are no longer interchangeable.** A token from the web UI login is refused
  by the package endpoints and a token from `npm login`, `docker login` or `cargo login` is refused by the panel
  API. (RPS-915)

### Panel REST API (`/api`, marked beta) — scripts and generated clients

- Removed: `GET /api/repos/{type}/info`, `GET /api/repos/{type}/count` and `POST /api/repos/{type}` (now `404`).
  Use `GET /api/repos?type=`, `GET /api/repos/counts` and `POST /api/repos` with `type` in the body; these accept a
  panel Bearer token only, not HTTP Basic. (RPS-1268)
- Deploy token rotation moved from `PUT /api/repos/{repo}/deploy-tokens/{id}` to
  `POST /api/repos/{repo}/deploy-tokens/{id}/actions/rotate`. (RPS-1269)
- npm scope lists moved to `GET /api/npm/scopes/{repo}/packages` and `GET /api/npm/scopes/{repo}/{scope}/packages`.
  (RPS-1010)
- npm panel routes (RPS-1781): the `package` literal between repo and name is gone
  (`GET /api/npm/packages/{repo}/{package}/versions` and `/tags`), scoped packages moved to
  `/api/npm/scopes/{repo}/{scope}/packages/{package}[/versions[/{version}]|/tags]`, and `GET
  /api/npm/packages/{repo}/{package}` is a package summary (`scopeName`, `packageName`, `latestVersion`, `createdAt`),
  no longer the latest version detail. Bodies are bare (no `msgId`/`data` envelope) and the deletes answer `204`.
- Docker panel routes (RPS-1781): bodies are bare and the deletes answer `204`. `GET /api/docker/images/{repo}/{image}`
  is the image row (the same item the list shows); `/summary` and the default-tag detail are gone. The cleanups moved to
  `DELETE /api/repos/{repo}/docker/orphan-layers` (`204`) and `DELETE /api/repos/{repo}/docker/untagged-manifests`
  (`200`, `deletedManifests` and `orphanLayersScheduled`); `/api/docker/images/blobs/...` and `/manifests/...` are `404`.
  An image name with several segments (`team/app`) is passed as `?image=team/app` with `-` as `{image}`. The manifest
  and config routes return the stored text as a JSON string.
- Go panel routes (RPS-1781): `GET /api/go/modules/{repo}/search` is gone, use `?q=` on `GET /api/go/modules/{repo}`.
  The `sumdb/supported` panel route is removed. Bodies are bare and the deletes answer `204`.
- Every list takes its text filter as `q`; the old names (`name`, `query`, `search`, `version`, `groupName`,
  `artifactName`) are ignored, so the list comes back unfiltered. Paging is `page`, `size` (1 to 100; more is `400`)
  and `sort` (an unknown property is `400`). Cargo, NuGet and Ruby lists default to 10 per page (was 20). (RPS-1269,
  RPS-885, RPS-933)
- Deploy token JSON is camelCase: `readOnly`, `expirationDate`, `createdAt` (a body with `read_only` or
  `expiration_date` is `400`). The Cargo panel responses are camelCase too (`maxVersion`, `updatedAt`,
  `packageName`, ...). An expiration date more than 365 days ahead is `400`. (RPS-1269, RPS-1435)
- Status codes: a failed login is `401` (was `403`); a missing, invalid or expired token is `401` (was `403`); a
  signed-in user without the `ADMIN` role is `403 accessDenied` (was `401`). (RPS-924, RPS-981, RPS-1284)
- `GET /api/repos/{repo}/format` answers the upper-case type (`MAVEN`, not `maven`). (RPS-1269)
- Repository settings: `releases`/`snapshots` are refused (`400`) for types other than Maven and NuGet, the PGP
  settings for types other than Maven, and a field left out of `PUT .../settings` now keeps its value instead of being
  reset to `false`. `searchable` is gone. (RPS-1210, RPS-1188, RPS-1200, RPS-1427)

### Behaviour changes

- **Failed sign-ins are rate limited:** 20 failed password or token checks per client address per minute, then
  `429 Too Many Requests` with `Retry-After`. Behind a reverse proxy, make it a trusted proxy that appends
  `X-Forwarded-For`, or every client shares one limit. Tune with `AUTH_THROTTLE_*`. (RPS-1092, RPS-1209)
- **Sessions:** everybody signs in to the web UI again once after the upgrade; a web UI session now ends after 24
  hours at most; changing a password or username ends that user's `docker login`, `npm login` and `cargo login`
  tokens at once. (RPS-916, RPS-972, RPS-1552)
- **The panel API no longer allows any origin by default.** With `APP_ALLOWED_ORIGINS` unset, Repsy used to answer
  browser requests from any origin and allow credentials; unset now means same-origin only and the API sends no CORS
  headers. The Docker image as normally run (web UI and API on one origin, `API_BASE_URL` empty) is not affected. If the
  web UI is served from another origin than the API (a separately hosted web UI, `API_BASE_URL` pointing at another
  host, or the Angular dev server), set `APP_ALLOWED_ORIGINS` to a comma-separated list of the exact origins of the web
  UI, for example `https://panel.example.com`; only those origins are then allowed. `mvn spring-boot:run` allows
  `http://localhost:4200` through the `dev` profile. (RPS-1590)
- **Browser security headers:** the repository port (9090) sends no CORS headers any more, so a web page that reads
  packages from it cross-origin stops working. The panel gets `X-Frame-Options: DENY` (it cannot be embedded in a
  frame), `Referrer-Policy` and a `Content-Security-Policy`; every response gets `X-Content-Type-Options: nosniff`.
  If the panel's `API_BASE_URL` points at another origin than the one serving the panel, set `APP_CSP_POLICY` (or
  `APP_CSP_ENABLED=false`). HSTS is opt-in (`APP_HSTS_MAX_AGE`). (RPS-1514, RPS-1131, RPS-1402)
- **`REPO_BASE_URL` now also sets the URLs the npm registry (`dist.tarball`) and the NuGet service index serve.**
  Check that it is your public repository URL; when it is unset they are derived from the request (`Host` and
  `X-Forwarded-*`). (RPS-1333, RPS-1432)
- **Upload size limits:** multipart uploads (PyPI, Helm, NuGet) up to 500 MB (`MULTIPART_MAX_*`), `gem push` 500 MB
  (`RUBY_MAX_GEM_SIZE`), Go module zips 500 MB (`GO_MAX_MODULE_ZIP_SIZE`), crates 100 MB (`CARGO_MAX_CRATE_SIZE`),
  `npm publish` 500 MB (`NPM_MAX_PUBLISH_SIZE`); larger is `413`. Maven POM and `maven-metadata.xml` are limited to
  10 MiB and a signature to 64 KiB. (RPS-1049, RPS-1055, RPS-1119, RPS-1121, RPS-1561)
- **Docker:** manifests are stored by digest and a tag is a pointer. Re-pushing a tag or deleting a tag keeps the old
  manifest (pullable by digest) and its layers on disk until you run **Delete untagged manifests** in the repository
  settings, and an image whose last tag is deleted stays listed as "No tags". Old manifest files are renamed by a
  background job 10 minutes after start. `DELETE /v2/<name>/manifests/<ref>` is new and needs an `ADMIN` and a
  token with the `delete` scope. (RPS-1216, RPS-1288, RPS-1434)
- **Maven uploads are checked more strictly:** a path outside the Maven layout, a POM whose `groupId` differs from its
  path, or an empty body is `400` (instead of `200` with nothing or an empty file stored); checksums follow the rules
  of their file; switching releases or snapshots off also refuses redeploys (`403`); a signature by an expired or
  revoked key is `422`; `HEAD` answers like `GET` (`404` for a missing file). Repsy now serves a generated
  `maven-metadata.xml` where none is stored and adds newly registered versions to a stored one. (RPS-1182, RPS-1193,
  RPS-1443, RPS-1183, RPS-1174, RPS-1202, RPS-1368, RPS-1369, RPS-1437)
- **npm:** the `name` in a publish body must match the URL (`400`); served packuments carry tarball URLs of this
  registry and no base64 `_attachments`. (RPS-1207, RPS-1333, RPS-1390)
- **PyPI:** an upload must carry a `sha256_digest` that matches the file (`400` otherwise). (RPS-1224, RPS-1225)
- **Go:** module paths are case-sensitive; a version must be valid Go semver and the `go.mod` module line must match
  the URL (`400`); `@v/list` of a module without versions is `404`, so `go` tries the next `GOPROXY` entry.
  (RPS-1232, RPS-1227, RPS-1228, RPS-1428)
- **NuGet:** `1.0.0+build` is the same version as `1.0.0` (versions stored with build metadata are moved at startup;
  see README "Upgrading" for conflicts); search and autocomplete leave SemVer 2.0.0-only versions out unless the client
  sends `semVerLevel=2.0.0`; a negative `skip` is `400` and `take` is capped at 1000; a nuspec that is not well-formed
  XML or carries a DOCTYPE is `400`. (RPS-996, RPS-1059, RPS-1275, RPS-1120, RPS-1075)
- **Helm:** an OCI push whose repository name differs from the chart name in `Chart.yaml` is `400`; manifests stored
  under such a name are moved to the chart name at startup. (RPS-978, RPS-1038)
- **Ruby:** a yanked version is left out of `/info` but its `.gem` stays downloadable. **Cargo:** crates are served
  under the name they were published with, index lines in publish order. (RPS-1235, RPS-1238, RPS-1212, RPS-1605)
- A request that loses a concurrent update is answered `503` with `Retry-After` on the repository port (clients
  retry). JSON on the repository port is gzip-compressed (`SERVER_COMPRESSION_ENABLED=false` turns it off).
  (RPS-1355, RPS-1359)
- New or renamed repositories cannot use a reserved name (`login`, `profile`, `repositories`, `users`, `security`,
  `not-found`, `api`, `assets`, `favicon.ico`, `counts`, `security-summary`) or start with `-`; usernames an admin
  creates or renames must be lower-case (`a-z`, `0-9`, `_`, `-`). Existing names keep working. (RPS-1158, RPS-1268,
  RPS-1100, RPS-1037)
- A user's password can be reset by creating a file named after the user in `/app/data/password-reset` (enabled by
  default; anyone who can write to that directory can reset passwords; `PASSWORD_RESET_MARKER_ENABLED=false` turns it
  off). (RPS-1107)
- The vulnerability scanner is now published as `repo.repsy.io/repsy/os/repsy-scanner-trivy` with the same tags as
  the application; run both images of the same release. (RPS-1400)
- `repsy-scanner-trivy` does not start without a `SCANNER_API_KEY` (missing, blank or an unresolved `${...}` placeholder),
  and Repsy with `SECURITY_SCANNER=enabled` does not start without a `TRIVY_SCANNER_API_KEY`; before, both started,
  the scanner accepting the literal text `${SCANNER_API_KEY}` as its key. Set the same secret on both, or leave the
  scanner disabled. (RPS-1663)
- The upgrade jobs (Docker manifest rename, NuGet version move) log their progress at `INFO`, which the default log
  level (`WARN`) hides; set `LOGGING_LEVEL_IO_REPSY=INFO` to follow them.

<!-- Maintainer, before publishing the release notes: (1) RPS-1615 is done: passwords are verified once with the legacy SHA-256 hash and upgraded to BCrypt on login; docs must say "no password reset when upgrading from v26.08.4", and the release that retires the legacy path needs its own announced reset. (2) Re-check commits merged after the audit (main 7ed2c6839, 2026-09-26). -->

## Upgrading

### Embedded H2 stops accepting writes (releases up to `v26.08.4`) (RPS-1676)

**Who is affected:** every published release, `v26.03.0` up to and including `v26.08.4`, that runs on the embedded H2 database. H2 was the default database of the Docker image until `26.08.0`; `v26.08.2` to `v26.08.4` use it when `DB_URL` points to H2. Installations on PostgreSQL are not affected.

**What happens:** these releases ship H2 2.4.240, which has a bug (h2database/h2database#4308, #4320, #4342; fixed in H2 2.5.250): a `CHECK (column IN (...))` constraint keeps the session that prepared it. The connection pool retires every connection after `max-lifetime` (30 minutes by default), and after that every insert or update of a table with such a constraint fails with `Check constraint invalid ... The database has been closed`. On the Docker image this shows up about 30 minutes after start: repositories cannot be created and logins cannot be recorded until the container is restarted.

**Fixed in:** the first release after `v26.08.4`, which ships H2 2.5.252 (`H2CheckConstraintAcrossConnectionsTest` pins it).

**For an image you cannot replace yet:** set `SPRING_DATASOURCE_HIKARI_MAX_LIFETIME=2147483647` so that the pool does not retire connections. `2147483647` milliseconds is about 24.8 days, so restart the container at least that often. This was verified on the `v26.08.4` image for a 200 second run (repository creation kept answering `200`; with `SPRING_DATASOURCE_HIKARI_MAX_LIFETIME=30000` the same probe failed with `500` from 20 seconds on); it was not run for the full 30 minutes. The reliable options are to upgrade or to use PostgreSQL. The embedded H2 database is meant for evaluation, so use PostgreSQL (`DB_URL=jdbc:postgresql://<host>:<port>/<database>`) for production.

### Embedded H2 loses recent changes when Repsy stops (`DB_CLOSE_ON_EXIT=FALSE`) (RPS-1857 / RPS-1977)

**Who is affected:** an installation on the embedded H2 database whose `DB_URL` ends in `;DB_CLOSE_ON_EXIT=FALSE`. That is the value the README listed as the H2 example up to `v26.08.5`, the default `DB_URL` of the Docker image of the releases that used H2 by default (up to `26.08.0`) and the one the `repsy-os` Helm chart set in its H2 mode up to chart `26.08.5`. Installations on PostgreSQL are not affected, and neither is an H2 `DB_URL` without that option.

**What happens:** with `DB_CLOSE_ON_EXIT=FALSE` H2 is never closed when the JVM exits, so whatever H2 still holds in memory is lost on an ordinary `docker stop` or restart: users created in the panel, the refresh token of a login, recent publishes. In a probe 11 of 11 recent changes were gone after a restart.

**Fixed in:** the first release after `v26.08.5`. The Docker image no longer sets the option, and Repsy runs `CHECKPOINT SYNC` when it stops, which also protects an installation that keeps the old `DB_URL`.

**What to do now, on any release:**

- Remove `;DB_CLOSE_ON_EXIT=FALSE` from `DB_URL` (for example `jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1`). This works on the releases already published; no image change is needed.
- Give the container a stop grace period well above Docker's default of 10 seconds, so that H2 can finish closing: `stop_grace_period: 120s` in Compose, `docker stop -t 120`, or `terminationGracePeriodSeconds` in Kubernetes. A JVM that is killed before it has closed H2 counts as a crash.
- A crash (a kill, a power loss) is still not safe on H2 2.5.250 and later: after an unclean stop the next start can lose changes that were committed earlier (RPS-1978). The embedded H2 database is meant for evaluation; use PostgreSQL for anything you cannot afford to lose.

### Artifact storage moved to `/app/data/storage` in the Docker image (RPS-1401)

Earlier images did not set `STORAGE_BASE_PATH`, so artifacts went to `/home/appuser/.repsy`, inside the container's writable layer and not on the `/app/data` volume: a recreated container kept its database and lost every artifact. The image now defaults `STORAGE_BASE_PATH` to `/app/data/storage`, on the volume.

**Who is affected:** an existing container whose artifacts are in `/home/appuser/.repsy` (a bind mount of it, or a container that is only restarted, never recreated).

**What happens:** on startup `entrypoint.sh` keeps using `/home/appuser/.repsy` when `STORAGE_BASE_PATH` is still the image default, `/app/data/storage` is empty and `/home/appuser/.repsy` holds data. It logs a `WARN: ... holds artifacts and /app/data/storage is empty` line, so nothing disappears on upgrade. Without a mount of that directory, recreating the container has always lost the artifacts; nothing can restore them.

**To move to the new default** (once): stop Repsy, copy the content of `/home/appuser/.repsy` into `/app/data/storage` (for example `docker cp repsy:/home/appuser/.repsy/. ./repsy-storage` and then copy that directory into the volume with a helper container, or bind-mount your old directory at `/app/data/storage`), and start again. Or set `STORAGE_BASE_PATH=/home/appuser/.repsy` explicitly and keep mounting it.

### `DB_HOST`, `DB_PORT` and `DB_DATABASE` are no longer read (RPS-1173 / RPS-1423)

Releases up to `v26.08.4` built the PostgreSQL URL from `DB_HOST`, `DB_PORT` and `DB_DATABASE`. Only `DB_URL` is read now, and the Docker image defaults it to an embedded H2 file. A container that is upgraded with the old variables and no `DB_URL` therefore starts on a new, empty H2 database: the panel shows a fresh installation and the PostgreSQL data looks lost (it is untouched).

Set `DB_URL=jdbc:postgresql://<host>:<port>/<database>` instead (with `DB_USERNAME` and `DB_PASSWORD`). To help, Repsy logs a `WARN` at startup whenever any of the three variables is set, whatever `DB_URL` is:

```
The environment variables DB_HOST, DB_PORT are no longer read: only DB_URL selects the database. To keep using PostgreSQL set DB_URL=jdbc:postgresql://pg:5432/repsy (with DB_USERNAME and DB_PASSWORD).
```

When the effective database is H2 it adds that Repsy is starting on the embedded H2 database, not PostgreSQL. It never prints `DB_URL` itself, since that may carry credentials. Repsy still starts.

### `npm unpublish` and Helm chart delete need the `ADMIN` role (RPS-1424)

Before this change, a `USER` account and a read-write deploy token could remove
stored files through two package clients although the web UI restricted that to `ADMIN`: `npm
unpublish` (one version or a whole package) and deleting a Helm chart version with `DELETE
/api/charts/<name>/<version>`. Both are manage operations now, like the web UI's delete and like
Docker's manifest delete: they need an `ADMIN` account, and a deploy token, read-write or read-only,
is refused for any manage operation in every format. See [Repository Access](#repository-access).

**Who is affected:** a CI job that runs `npm unpublish` or deletes chart versions with a deploy token
or with a non-admin account. It now gets `401` and the command fails. Use an `ADMIN` account for
those jobs, or delete the version in the web UI.

**What does not change:** `npm publish`, `npm deprecate`, `npm dist-tag add` and `rm`, `cargo yank`,
NuGet unlist and relist, `gem yank` and publishing a Helm chart still need only write access, so a
read-write deploy token keeps running them.

### Docker manifests are content-addressed (RPS-1216)

Docker manifests used to be stored as a child of a tag: pushing a tag again with a new manifest
rewrote the tag's manifest in place, so the previous manifest could no longer be pulled by its
digest (`image@sha256:...`). A manifest is now stored once per image and digest, and a tag is only a
pointer to it. Upgrading needs a database migration (`V0024`) and renames the stored manifest files.

**Back up the database and the storage directory before upgrading.** Flyway migrations are
forward-only, and once the manifest files have been renamed the previous version can no longer read
them: to go back, restore the backup. (The previous version cannot push against the migrated schema
either.)

**What the migration does** (in one transaction, on PostgreSQL and on H2):

- one `docker_manifest` row per image and digest: the copies that older versions kept per tag (and
  the rows they added for the children of a multi-platform tag) are folded into the row of the
  original push;
- each tag points to the row of its digest; the extra `sha256:...` and `sha512:...` tags that a
  digest-pushed index or a `sha512` push left behind are removed (their manifests stay, pullable by
  digest), and so is a tag that already answered `404` because its manifest row was gone;
- a multi-platform tag's children are recorded as the index's references;
- rows of failed pushes that belonged to no tag are removed.

**The file rename** is done by a background job that starts 10 minutes after the application
(`DOCKER_MANIFEST_LAYOUT_REPAIR_INITIAL_DELAY`), reads every legacy manifest file, checks that its
bytes hash to the recorded digest, renames it to `manifests/<digest>` and records the `sha512`
digest. It is idempotent and resumable: a rerun (or a restart in the middle) finishes what is left.
Until a manifest has been renamed it is served from its old file name, so pulls keep working during
and after the upgrade. A manifest whose file is missing or does not match its digest is logged at
`WARN` and left exactly as it was. Progress and results are logged at `INFO`
(`Docker manifest layout repair: ...`).

### NuGet versions with build metadata (RPS-996 / RPS-1059 / RPS-1123)

NuGet ignores build metadata when it compares versions: `1.0.0+a` and `1.0.0` are the same version. The first release that contains RPS-996 (a version is stored, and found, by its version without build metadata), RPS-1059 (the migration below) and RPS-1123 (no lookup by the old spelling any more) stores a pushed `1.0.0+a` as `1.0.0`. The latest release, `v26.08.4`, contains none of these changes, so this applies starting with the next release.

**What happens:** versions that an earlier release stored with build metadata (`1.0.0+a`, in a directory of its own) are moved to their version without it (`1.0.0`) by a runner that starts with the application: it copies the files, renames the database row and the scans, and removes the old directory. It is idempotent, and a version that fails is retried on the next start. A database without such versions costs one query and logs nothing. Progress is logged at `INFO` (`NuGet versions stored with build metadata: ...`).

**Conflicts:** when `1.0.0` already exists next to `1.0.0+a` the runner cannot decide which upload is the right one. It leaves both, logs each conflict (repository, package, version) at `WARN` on every start, and never drops one. Until you act, a request for `1.0.0+a` is answered with the files of `1.0.0`, and both still show in the version list.

**To resolve a conflict:** compare both uploads and then

- to keep `1.0.0` and drop the other one, delete the `1.0.0+a` entry in the web UI. This removes only that entry and its directory;
- to keep the other upload, delete `1.0.0` in the web UI and restart Repsy: the runner then promotes `1.0.0+a` to `1.0.0`.

Deleting `1.0.0+a` when there is no such entry (the usual case) still deletes `1.0.0`, since they are one version. Releases before this change deleted `1.0.0` in both cases, so a conflict could not be cleaned up by deleting its entry.

**Removal of the runner:** it is kept in this release and in every release within about six months of it. It is removed in the first release after that (about `27.03.x`), together with this section and with the sentence "Installations older than N must upgrade to N..27.02 first." (N is the release that first contains the runner, and 27.02 the last release that still has it). An installation that skips from an older release to one without the runner keeps its versions stored with build metadata: they are not served, and the panel shows them under their old spelling.

## Configuration

### Environment Variables

| Variable | Description | Default |
|----------|-------------|---------|
| `ADMIN_INITIAL_PASSWORD` | Initial admin password. Only applied on first startup when no admin exists. | *(empty)* |
| `DB_URL` | JDBC database URL. The Docker image defaults to the embedded H2 database; running from source (`mvn spring-boot:run`) defaults to PostgreSQL on `localhost:5432` instead. `DB_HOST`, `DB_PORT` and `DB_DATABASE` are not read (Repsy warns at startup if they are set). On H2, a `CHECKPOINT SYNC` after every write (RPS-1556) keeps a crash right after a publish from losing the last commit even though the client was told it succeeded. | `jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1` (image only) |
| `DB_USERNAME` | Database username | `repsy` |
| `DB_PASSWORD` | Database password | `repsy123` |
| `STORAGE_BACKEND` | Where artifact bytes are stored. `file-system` (the default) uses `STORAGE_BASE_PATH`. Any other value switches the file system storage off and needs a jar that provides a `StorageStrategyRegistry` bean: put it in `/app/ext` and the image starts with it on the classpath (see [Storage backend](#storage-backend-plugins)). | `file-system` |
| `STORAGE_BASE_PATH` | Base directory for artifact file storage. Set to a path inside `/app/data` (e.g. `/app/data/storage`) to persist artifacts with a single volume mount (the Docker image already does). Deleting a repo, a package or a version moves its files into a `trash/` directory of the protocol (for example `maven/trash`) first; the trash older than `TRASH_RETENTION` is removed every day (see `TRASH_CLEANUP_ENABLED`). | `~/.repsy` (`/app/data/storage` in the Docker image) |
| `STORAGE_ENCRYPTION_ENABLED` | Encrypts the content of every stored object (RPS-2950) with AES-256-GCM streaming encryption, one data key per repository, so the storage (a directory or an S3 bucket) only holds ciphertext. The file and directory names below each repository are encrypted too (AES-256-SIV, RPS-2967), so the storage shows no package name, version or file name. A name too long for its encrypted form (more than 175 bytes, or past 400 characters of encrypted path) is stored under a 44-character keyed hash, with its encrypted name in a small `.name` object beside it, so names of any length are stored and listed. A path still has to fit in 850 characters once encrypted: every segment adds at least 22 characters, so only a path of some 35 or more very short segments (such as a Go module path `a/b/c/...`) is refused with `invalidStoragePath`. Always on with `STORAGE_BACKEND=repsy-cloud`. The master key comes from `STORAGE_ENCRYPT_KEY`, or is generated by an ADMIN on the key page (Security, Storage encryption) at the first setup, which does not finish until the recovery file is downloaded and confirmed; until then nothing is stored or read (503 `storageEncryptionSetupRequired`). Once set up, Repsy does not start with a missing or wrong key (RPS-2951). Sizes, usage and listings stay in plaintext sizes. Turn it on for a new installation only: objects stored before it are refused. To encrypt an existing installation, migrate it to `repsy-cloud` storage instead (see [Migrating to encrypted storage](#migrating-to-encrypted-storage)) | `false` |
| `STORAGE_ENCRYPT_KEY` | The master key that wraps the per-repository data keys of `STORAGE_ENCRYPTION_ENABLED`: base64 of at least 16 random bytes, e.g. `openssl rand -base64 32`. Back it up and keep it apart from the storage and the database: without it no stored object can be read. Wins over `STORAGE_ENCRYPT_KEY_FILE`. Use it, from a secret, to keep the key apart from the data | empty |
| `STORAGE_ENCRYPT_KEY_FILE` | Where the master key generated on the key page is kept (RPS-2951), on the local disk only, never in the storage backend: mode 0600 in a 0700 directory marked `.repsy-no-backup`; Repsy does not start if its group or others may read it. It has the format of the recovery file, so copying a recovery file there restores a lost installation (with its database). On the `file-system` backend it sits next to the data under `STORAGE_BASE_PATH`: that protects against a stolen bucket or object store, not a stolen disk. To keep the key apart from the data, set `STORAGE_ENCRYPT_KEY` from a secret instead. The recovery file is needed either way | `${STORAGE_BASE_PATH}/keys/storage-master-key.txt` |
| `STORAGE_MIGRATION_TARGET` | The storage backend an existing installation migrates to, encrypted (RPS-2970): `repsy-cloud`, provided by the Repsy Cloud storage plugin in `/app/ext`. Set, it turns on the master key of `STORAGE_ENCRYPTION_ENABLED` and the migration on the key page; the installation keeps serving from `STORAGE_BACKEND` until you switch. See [Migrating to encrypted storage](#migrating-to-encrypted-storage) | empty |
| `STORAGE_ENCRYPT_KEY_PREVIOUS` | Rotates a master key that comes from `STORAGE_ENCRYPT_KEY` (RPS-2952): set the new key in `STORAGE_ENCRYPT_KEY` and the current one here, then restart. At startup Repsy rewraps the key of every repository under the new master key in one transaction, writes no stored object and retires the old key; then remove this variable and download the recovery file of the new key. A generated key is rotated on the key page instead, which generates the new key and rewraps only once its recovery file is downloaded and confirmed. The key page also rekeys a repository: it gets a new data key, and its objects, content and names, are re-encrypted in the background while the repository stays readable and writable; a restart resumes an interrupted rekey, and the old data key is deleted at the end. The keys of a deleted repository are deleted (crypto-shredding) once its trash window (`os.app.storage.file-system.trash-retention`, 7 days) is over, so no copy of its objects can be decrypted afterwards | empty |
| `OS_APP_JWT_SECRET` | JWT signing secret. If not set, a random 256-bit secret is generated on every startup — every restart/redeploy invalidates all existing sessions, forcing every user to log in again. Set a stable, secure random value for any production/self-host deployment. | *(random, regenerated on every startup)* |
| `SERVER_PORT` | Repository operations port | `9090` |
| `API_PORT` | Backend API and Frontend web UI port | `8080` |
| `SERVER_COMPRESSION_ENABLED` | Gzip-compress JSON answers of 1 KB or more on the repository port (an npm packument of a package with many versions is megabytes of JSON). Set to `false` when a reverse proxy in front already compresses | `true` |
| `H2_TCP_SERVER_ENABLED` | Enable the H2 TCP server. It binds loopback-only, so it is reachable only from inside the same container/host, not from an external client | `false` |
| `H2_TCP_SERVER_PORT` | H2 TCP server port | `9092` |
| `SECURITY_SCANNER` | Enables vulnerability scanning of pushed artifacts (`enabled`/`disabled`) | `disabled` |
| `TRIVY_SCANNER_BASE_URL` | Base URL of the `repsy-scanner-trivy` service | `http://localhost:8090` |
| `TRIVY_SCANNER_API_KEY` | Shared API key sent to the scanner service (must match its `SCANNER_API_KEY`). **Required when `SECURITY_SCANNER=enabled`**: Repsy does not start with it blank or unset, and the scanner does not start without its own `SCANNER_API_KEY`. The scanner's own settings (`SCANNER_API_KEY`, `TRIVY_TIMEOUT_SECONDS`, `TRIVY_DB_REPOSITORY`, ...) are listed in [`repsy-scanner-trivy/README.md`](./repsy-scanner-trivy/README.md) | *(none; unused while the scanner is disabled)* |
| `DOCKER_INTERNAL_REGISTRY_BASE_URL` | Base URL the scanner uses to pull Docker images from this instance's own registry | `http://localhost:9090` |
| `TRIVY_REQUEST_TIMEOUT_SECONDS` | How long Repsy waits on the scanner at one time: for its answer once a request has been sent in full, and for the scanner to accept more of an upload it has stopped reading. It does not limit how long an artifact takes to upload, so a large artifact (up to 500 MB) still scans on a slow link; a submit as a whole is cut off after `TRIVY_MAX_SCAN_DURATION_SECONDS`. A submit that fails on this timeout is not retried | `10` |
| `TRIVY_ADVISORY_LOOKUP_MAX_CONCURRENCY` | How many npm audit lookups (see [Auditing npm packages](#auditing-npm-packages)) run on the scanner at once; an audit that finds no free place within `TRIVY_ADVISORY_LOOKUP_MAX_WAIT_MILLIS` is answered from the stored findings only. Each lookup is bounded by `TRIVY_REQUEST_TIMEOUT_SECONDS` and never delays a scan | `2` |
| `TRIVY_ADVISORY_LOOKUP_MAX_WAIT_MILLIS` | How long an npm audit waits for a free lookup place, in milliseconds | `2000` |
| `TRIVY_POLL_INTERVAL_MS` | How often Repsy asks the scanner for the status of an unfinished scan | `3000` |
| `TRIVY_MAX_SCAN_DURATION_SECONDS` | How long Repsy waits for a scan to finish, uploading the artifact to the scanner included, before it marks the scan failed | `330` |
| `TRIVY_SUBMIT_MAX_ATTEMPTS` | How many times Repsy submits a scan when it cannot reach the scanner (connection refused, DNS failure, connection reset, as while the scanner restarts), the first submit included. `1` turns the retry off. A scanner that answers with an error or does not answer in time is not retried; re-run that scan from the panel (1 to 5) | `3` |
| `TRIVY_SUBMIT_RETRY_INITIAL_DELAY_SECONDS` | Wait before the first retry of an unreachable scanner (1 to 300) | `15` |
| `TRIVY_SUBMIT_RETRY_MAX_DELAY_SECONDS` | Longest wait before any retry; the wait grows fourfold per retry (15 s, then 60 s). Keep the waits well below `TRIVY_MAX_SCAN_DURATION_SECONDS`, and note a pending retry is lost when Repsy restarts (the scan is then marked failed after that duration) (initial delay to 300) | `60` |
| `BASIC_AUTH_CACHE_ENABLED` | Remember successful HTTP Basic password checks, so a client that sends its username and password on every request pays for one password verification instead of one per request. See [Authenticating from CI](#authenticating-from-ci). | `true` |
| `BASIC_AUTH_CACHE_TTL_SECONDS` | How long a remembered password check stays valid | `300` |
| `BASIC_AUTH_CACHE_MAX_ENTRIES` | How many remembered password checks are kept | `10000` |
| `AUTH_THROTTLE_ENABLED` | Limit the failed password checks of one client (HTTP Basic, unrecognised Bearer tokens and web UI login), so a flood of wrong credentials cannot keep the CPU busy with password verification. A client over the limit is answered with `429 Too Many Requests`. See [Authenticating from CI](#authenticating-from-ci). | `true` |
| `AUTH_THROTTLE_MODE` | `enforce`, `observe` or `off`. In `observe` a client over the limit is logged at `INFO` and counted in the `repsy.auth.throttle_would_block` meter but never refused, to tune the limits before enforcing. `AUTH_THROTTLE_ENABLED=false` is the older spelling of `off` | `enforce` |
| `AUTH_THROTTLE_MAX_FAILURES` | How many failed password checks one client may make per window before its next password check is refused | `20` |
| `AUTH_THROTTLE_WINDOW_SECONDS` | Length of the window in seconds. When it ends, the client starts again with a clean count | `60` |
| `AUTH_THROTTLE_MAX_CLIENTS` | How many clients are tracked at once | `10000` |
| `AUTH_THROTTLE_BAN_SECONDS` | How long a client that keeps guessing is refused outright (see `AUTH_THROTTLE_BAN_AFTER_BLOCKED_WINDOWS`). `0` turns the ban off. The ban is kept in memory, so a restart clears it | `3600` |
| `AUTH_THROTTLE_BAN_AFTER_BLOCKED_WINDOWS` | How many windows in a row a client must have used up its failed password checks in before it is banned | `3` |
| `PROBE_THROTTLE_MODE` | `enforce`, `observe` or `off`. Bans a client that sends probes: path traversal (`../`, also encoded), secret-hunting paths (`.env`, `/proc/self/`, `.git/`...), a NUL byte, or `TRACE`/`PROPFIND` on the API port, and, on the API port, requests for scripts the server does not have (`.php`), SQL injection, XSS, command injection and SSRF payloads, Log4Shell and template-injection probes, and known scanner User-Agents. A banned client is answered `429` with `Retry-After` on every path. In `observe` it is logged and counted in `repsy.security.probe_would_block` but never refused. A path traversal on the API port is answered `404` in every mode but `off`. Requests a browser marks `Sec-Fetch-Site: cross-site` or `same-site` are never counted, so another site cannot get a visitor banned. Bans are held in memory per instance (RPS-2319) | `enforce` |
| `PROBE_THROTTLE_MAX_STRIKES` | Strikes that ban a client within one window. A traversal or secret path weighs 5, a NUL byte or abused method 3 | `10` |
| `PROBE_THROTTLE_WINDOW_SECONDS` | Length of the strike window in seconds | `60` |
| `PROBE_THROTTLE_BAN_SECONDS` | How long a banned client is refused | `3600` |
| `PROBE_THROTTLE_MAX_CLIENTS` | How many clients are tracked at once | `10000` |
| `PROBE_THROTTLE_ALLOWLIST` | Comma-separated addresses or CIDR ranges (`10.0.0.0/8,192.0.2.5`) that are never counted, for example an internal vulnerability scanner | empty |
| `PROBE_THROTTLE_SIGNALS_<FAMILY>_ENABLED`, `..._WEIGHT`, `..._API_PORT_ONLY` | Switch off, reweigh or widen to the protocol port one signal family (weights in brackets): `TRAVERSAL` (5), `SECRET_PATH` (5), `NULL_BYTE` (3), `METHOD_ABUSE` (3), `SCRIPT_TARGET` (3, `.php`, `wp-login`, phpMyAdmin; not for a browser navigating and not under `/api/`, where stored names travel), `SQLI` (2, `union select`, `sleep(`), `XSS` (2), `CMDI` (2, query only), `SSRF_URL` (3, query only), `LOG4SHELL` (5, `${jndi:`, every port), `SSTI` (2), `DOUBLE_ENCODED` (1), `OVERLONG_URI` (1, over 2048 characters), `SCANNER_UA` (3, a known scanner's User-Agent; never bans alone). All but `TRAVERSAL`, `NULL_BYTE`, `LOG4SHELL` and `SCANNER_UA` are API port only by default | `true`, the weights given |
| `PASSWORD_RESET_MARKER_ENABLED` | Reset a user's password when a file named after the user is created in `PASSWORD_RESET_MARKER_DIR`. Nothing is reachable over the network: it takes write access to that directory. See [Forgot admin password?](#forgot-admin-password). Set it to `false` to switch the feature off | `true` |
| `PASSWORD_RESET_MARKER_DIR` | Directory watched for password reset marker files. The Docker image sets it to `/app/data/password-reset`, on the persisted volume, whatever `STORAGE_BASE_PATH` is | `<STORAGE_BASE_PATH>/password-reset` (`/app/data/password-reset` in the image) |
| `PASSWORD_RESET_MARKER_POLL_INTERVAL` | How often a running instance looks into the directory (ISO-8601 duration, at least `PT1S`). A marker created while the application is stopped is applied once at startup | `PT5S` |
| `RETENTION_ENABLED` | Run the retention policies of the repos (every format but Docker, which has its cleanup policy). A policy is created disabled and deletes nothing until a manager of the repo enables it in the repo settings; set this to `false` to switch every policy off | `true` |
| `RETENTION_INTERVAL` | How often the scheduler looks for due retention policies, which is also how late "Run now" can start (ISO-8601 duration) | `PT1M` |
| `RETENTION_INITIAL_DELAY` | How long after startup the first retention pass runs (ISO-8601 duration) | `PT3M` |
| `RETENTION_BATCH_SIZE` | The most retention policies one pass runs | `20` |
| `RETENTION_MAX_DELETIONS_PER_RUN` | The most versions one run of a policy deletes, the oldest first; the next run goes on | `500` |
| `RETENTION_HISTORY_RETENTION` | How long the history of the retention runs is kept (ISO-8601 duration) | `P90D` |
| `AUDIT_RETENTION` | How long an audit log event is kept (ISO-8601 duration); `P0D` keeps every event. An hourly purge deletes the older ones in batches | `P365D` |
| `AUDIT_MAX_FAILURES_PER_MINUTE` | How many failed or refused attempts (a wrong password, a refused token) one source IP may add to the audit log in a minute; the rest are only logged | `30` |
| `AUDIT_PURGE_INTERVAL` | Time between two runs of the audit log purge (ISO-8601 duration) | `PT1H` |
| `AUDIT_PURGE_BATCH_SIZE` | Audit events deleted per transaction by the purge | `1000` |
| `AUDIT_PURGE_MAX_BATCHES_PER_RUN` | Batches one purge run deletes at most; the rest waits for the next run | `50` |
| `ABANDONED_UPLOAD_CLEANUP_ENABLED` | Periodically delete Docker and Helm OCI blob uploads that were started and never finished (aborted pushes), and release the disk usage they were charged for | `true` |
| `ABANDONED_UPLOAD_TTL` | How long an upload can go without receiving data before it counts as abandoned (ISO-8601 duration) | `PT24H` |
| `ABANDONED_UPLOAD_CLEANUP_INTERVAL` | How often the cleanup runs (ISO-8601 duration) | `PT1H` |
| `ABANDONED_UPLOAD_CLEANUP_INITIAL_DELAY` | How long after startup the first cleanup runs (ISO-8601 duration) | `PT10M` |
| `PENDING_SIGNATURE_TTL` | How long a Maven signature that arrived before the file it signs is held (ISO-8601 duration, see [Signed Maven Deploys](#signed-maven-deploys)); older ones are deleted | `PT24H` |
| `PENDING_SIGNATURE_PURGE_INTERVAL` | How often the held signatures older than `PENDING_SIGNATURE_TTL` are deleted (ISO-8601 duration) | `PT15M` |
| `PENDING_SIGNATURE_PURGE_ENABLED` | Delete the expired held Maven signatures; set to `false` to keep them | `true` |
| `TRASH_CLEANUP_ENABLED` | Periodically empty the storage trash: what you delete (a repo, a package or a version) is moved into a `trash/` directory of its protocol first, and this job removes it from the disk for good once it is older than `TRASH_RETENTION`. **The first run after an upgrade deletes all the trash older than `TRASH_RETENTION` that has piled up so far, and that cannot be undone.** Set it to `false` to keep the trash | `true` |
| `TRASH_RETENTION` | How long deleted items stay in the trash before they are removed for good (ISO-8601 duration, at least `P1D`; a shorter value stops the application from starting). Raise it to keep deleted items recoverable for longer | `P7D` |
| `TRASH_CLEANUP_INTERVAL` | How often the trash is emptied (ISO-8601 duration) | `PT24H` |
| `TRASH_CLEANUP_INITIAL_DELAY` | How long after startup the first trash cleanup runs (ISO-8601 duration) | `PT15M` |
| `DOCKER_MANIFEST_LAYOUT_REPAIR_ENABLED` | After upgrading past RPS-1216, rename the Docker manifest files of earlier versions (named after the tag they were pushed under) to `manifests/<digest>` and record their `sha512` digest. Until a manifest is repaired it is served from its old file name, so switching the job off only delays the cleanup. See [Upgrading](#docker-manifests-are-content-addressed-rps-1216) | `true` |
| `DOCKER_MANIFEST_LAYOUT_REPAIR_INITIAL_DELAY` | How long after startup the first repair pass runs (ISO-8601 duration) | `PT10M` |
| `DOCKER_MANIFEST_LAYOUT_REPAIR_INTERVAL` | How often the repair pass runs again (ISO-8601 duration); once nothing is left to repair it costs one query | `PT24H` |
| `MULTIPART_MAX_FILE_SIZE` | Largest single file a multipart upload may carry: the package archive of a PyPI (`twine upload`), Helm (`POST /{repo}/api/charts`) or NuGet push. A larger upload is answered with `413`. Accepts a size such as `100MB` or `1GB`. A Helm chart is copied to a temporary file (in `java.io.tmpdir`) while it is checked and stored, not held in memory, so keep that directory on a disk with room for the largest chart | `500MB` |
| `MULTIPART_MAX_REQUEST_SIZE` | Largest total size of a multipart request, all parts included. Keep it at least as large as `MULTIPART_MAX_FILE_SIZE` | `500MB` |
| `RUBY_MAX_GEM_SIZE` | Largest gem a `gem push` may carry (the raw request body, so the multipart limits do not apply to it). A larger gem is answered with `413`. The gem is copied to a temporary file (in `java.io.tmpdir`) while it is checked and stored, not held in memory. Accepts a size such as `100MB` or `1GB` | `500MB` |
| `CARGO_MAX_CRATE_SIZE` | Largest `.crate` a `cargo publish` may carry (a length-prefixed field inside Cargo's own wire format, so neither the multipart limits nor `MULTIPART_MAX_FILE_SIZE` apply to it). A larger crate is answered with `413`. The crate is copied to a temporary file (in `java.io.tmpdir`) while it is checked and stored, not held in memory. crates.io itself defaults to `10MB`; raise this if you publish larger internal crates. Accepts a size such as `100MB` or `1GB` | `100MB` |
| `NPM_MAX_PUBLISH_SIZE` | Largest `npm publish` body a client may send: the packument plus its base64-encoded tarball (the raw request body, so the multipart limits do not apply to it), roughly 4/3 of the tarball's own size. A larger publish is answered with `413`, checked from `Content-Length` and again while the body is read. Accepts a size such as `100MB` or `1GB` | `500MB` |
| `APP_ALLOWED_ORIGINS` | Comma-separated list of exact origins (e.g. `https://panel.example.com,https://panel-staging.example.com`) the panel API accepts cross-origin, credentialed requests from. **Unset (the default) means same-origin only: the panel API sends no CORS headers**, which is what the Docker image needs, since it serves the panel and the API from one origin. Set it when the panel is served from a different origin than the API (a separately hosted SPA, or `API_BASE_URL` pointing elsewhere). The CSP `connect-src` names the same origins. See [Cross-Origin Requests (CORS)](#cross-origin-requests-cors) | *(empty, same-origin only)* |
| `APP_HSTS_MAX_AGE` | `max-age` in seconds of a `Strict-Transport-Security` header. `0` or unset never sends it (the default). When positive, it is sent only on a secure request (a TLS listener, or a reverse proxy that forwards `X-Forwarded-Proto: https`), on both ports. HSTS applies to a whole host, not a port, so leave it off when the same host also serves the panel over plain HTTP (for example `:8080` plain beside `:8443` TLS). See [Security headers](#security-headers) | `0` (off) |
| `CONNECTOR_ENABLED` | Turns on the consent flow of connected applications (RPS-2660): the `/connector/auth` page, its one-time code and the server-to-server exchange of the code for a connector token (`rat-...`), a panel API credential that package managers cannot use. It is for the remote MCP gateway of Repsy Cloud; Repsy OS has no use for it. While off, every route of the flow answers 404 | `false` |
| `CONNECTOR_REDIRECT_URIS` | The redirects of the applications that may ask for a consent, comma-separated and compared as exact strings: absolute `https` URIs without a fragment (plain `http` only on a loopback host). Repsy refuses to start with any other value | empty |
| `SSO_ENCRYPT_KEY` | The key that encrypts the OIDC client secret of the single sign-on connection at rest (RPS-2930): base64 of at least 16 random bytes, e.g. `openssl rand -base64 32`. While unset, an OIDC connection cannot be saved (`ssoEncryptKeyNotConfigured`). Back it up: without it the stored secret cannot be read and has to be entered again | empty |
| `PROXY_ENCRYPT_KEY` | The key that encrypts the passwords of private upstreams of proxy repositories at rest (RPS-2977): base64 of at least 16 random bytes, e.g. `openssl rand -base64 32`. While unset, an upstream with a password cannot be saved (`proxyEncryptKeyNotConfigured`). Back it up: without it the stored passwords cannot be read and have to be entered again | empty |
| `PROXY_ALLOWED_HOSTS` | Comma-separated hosts an upstream of a proxy repository may have on a private or loopback address, such as another registry on your own network. Any other upstream has to resolve to a public address (`outboundUrlNotAllowed`) | empty |
| `PROXY_METADATA_TTL` | How long a cached `maven-metadata.xml` or `-SNAPSHOT` file, the tag of a Docker image, the package document of an npm package, the index of a Cargo crate or a PyPI project, the version list, `@latest` or a version query of a Go module, the `index.yaml` of a Helm upstream, the version list and registration of a NuGet package, or the compact index of a Ruby repository, of a proxy repository is served before its upstream is asked again (ISO-8601 duration) | `PT15M` |
| `SSO_SAML_SP_KEY` | The SAML service provider's RSA private key in PEM (PKCS#8), which signs the SAML requests of the single sign-on connection. While it or `SSO_SAML_SP_CERT` is unset, SAML cannot be chosen (`ssoSamlNotConfigured`); a key that cannot be read stops Repsy at startup | empty |
| `SSO_SAML_SP_CERT` | The X.509 certificate of `SSO_SAML_SP_KEY` in PEM, published in the service provider metadata | empty |
| `SSO_SAML_SP_KEY_NEXT` | During a key rotation, the next service provider key in PEM; its certificate is published next to the current one, so the identity providers can take it before it signs | empty |
| `SSO_SAML_SP_CERT_NEXT` | The certificate of `SSO_SAML_SP_KEY_NEXT` in PEM | empty |
| `SSO_DISABLED` | The recovery switch of an instance that single sign-on locks out (RPS-2933): `true`, read at startup, switches the SSO connection off and stops requiring SSO, recorded in the audit log as `sso.connection.disable`. While it is set the connection cannot be switched on (`ssoDisabledByEnvironment`); after it is removed the connection stays off until an ADMIN switches it on. An ADMIN with a password is never held to SSO, so it does not need this switch to sign in | `false` |
| `SSO_HTTP_ALLOWED_HOSTS` | Comma-separated hosts of a test identity provider that the single sign-on may call over plain http and on a private or loopback address (RPS-2931). Leave it empty in production: every call to the IdP is then https to a public address | empty |
| `SSO_SAML_METADATA_REFRESH_CRON` | When the identity provider of a SAML connection is read from its metadata URL, the schedule on which the URL is read again (RPS-2932), so a rolled IdP certificate is taken without an administrator (Spring cron, six fields) | `0 17 3 * * *` |
| `APP_CSP_ENABLED` | Send a `Content-Security-Policy` header with the panel SPA and its static assets (JSON API responses are unaffected). See [Content Security Policy](#content-security-policy) | `true` |
| `APP_CSP_REPORT_ONLY` | Send `Content-Security-Policy-Report-Only` instead of the enforcing header: violations are reported (in a browser that supports the Reporting API and is told where to send reports), nothing is blocked. Useful while rolling out a widened or replaced policy | `false` |
| `APP_CSP_POLICY` | Overrides the built-in Content-Security-Policy outright, so an operator can widen it (for example to allow a CDN or font host) without a rebuild. See [Content Security Policy](#content-security-policy) for the built-in policy | *(empty, built-in policy)* |

**Important Notes:**

- **Admin Username**: `admin`
- **Admin Initial Password**: Only applied when no admin user exists in the database. After first run, change your password through the application interface.
- **OS_APP_JWT_SECRET**: If left unset, a new random secret is generated in memory on every container start — since it isn't persisted, this means every restart or redeploy silently invalidates every issued access/refresh token, logging every user out at once. For any production or self-host deployment, set this to a fixed, securely generated value (e.g. `openssl rand -base64 32`) and keep it unchanged across restarts.

### Storage backend plugins

`STORAGE_BACKEND` (property `os.app.storage.backend`) defaults to `file-system`, which stores artifacts under `STORAGE_BASE_PATH`. With any other value Repsy does not create the file system strategies, so a jar on the classpath has to provide a `StorageStrategyRegistry` bean (one `StorageStrategy` per repository type, see `libs/storage/storage-gateway`); without one the application does not start.

The Docker image looks for such jars in `/app/ext`. When the directory holds at least one `*.jar`, `entrypoint.sh` starts Spring Boot's `PropertiesLauncher` with `-Dloader.path=/app/ext`, so those jars join the classpath. With the directory empty or missing the image starts exactly as before (`java -jar app.jar`). Build a derived image with `FROM` this image and `COPY` the jars into `/app/ext`. The storage interface has no stability promise between releases: build a plugin against the Repsy release it runs on.

### Database backup and restore

The stored artifacts are useless without the database: it holds the repositories, the versions and the wrapped keys of the storage encryption. Repsy backs the database up on a schedule, encrypted, so the loss of the machine does not lose the data (RPS-2971).

- **When.** Off by default, on with `STORAGE_BACKEND=repsy-cloud`; `REPSY_BACKUP_ENABLED` overrides both. The backup needs the storage encryption (`STORAGE_ENCRYPTION_ENABLED`, always on with `repsy-cloud`): Repsy does not start with the backup on and the encryption off.
- **What.** H2 is dumped with `SCRIPT` (SQL from one snapshot, which a later H2 version still reads), PostgreSQL with `pg_dump` in its custom format; the image carries the PostgreSQL 18 client, which also dumps older servers. A manual installation needs `pg_dump` and `pg_restore` of the server's major version or newer on the `PATH`, or at `REPSY_BACKUP_PG_DUMP` and `REPSY_BACKUP_PG_RESTORE`.
- **How it is protected.** The dump is encrypted before it leaves the machine (AES-256-GCM streaming, the algorithm of the artifacts) with a key derived from the storage master key (HKDF-SHA-256), and only the ciphertext is stored. The plaintext dump exists only in an owner-only temporary directory during the run. Each backup is named `repsy-db-<time>-<master key id>.<h2|postgresql>.rbk`.
- **Where.** With `repsy-cloud`, under the `backups/` prefix of the account in Repsy Cloud, through the storage plugin; until the plugin of your release provides that store, set `REPSY_BACKUP_S3_BUCKET` (the backup then reports why it cannot run, in the log and the panel, and the start goes on). Otherwise in the S3 bucket of `REPSY_BACKUP_S3_BUCKET` when it is set, else in `REPSY_BACKUP_DIRECTORY`. A directory on the same disk survives a damaged database, not a lost machine.
- **Keeping.** The newest `REPSY_BACKUP_KEEP` backups are kept; older ones are deleted after each successful backup.
- **Master key rotation.** A rotation (`STORAGE_ENCRYPT_KEY_PREVIOUS` or the key page) does not rewrite the stored backups. Repsy backs up under the new key within `REPSY_BACKUP_KEY_CHECK_INTERVAL` of the rotation, so the newest backup always opens with the current recovery file. Keep the recovery file of the old key until its backups have aged out, if you may need them.
- **In the panel.** Security, Storage encryption shows the backups and the last runs, and backs up on demand (`GET /api/database-backups`, `POST /api/database-backups/actions/run`, ADMIN with a login). The audit log records `database-backup.start`, `database-backup.create` and `database-backup.restore`.

| Variable | Description | Default |
| --- | --- | --- |
| `REPSY_BACKUP_ENABLED` | Turns the scheduled backup on or off | on with `repsy-cloud`, else off |
| `REPSY_BACKUP_CRON` | When it runs, a Spring cron expression (seconds first) | `0 30 2 * * *` |
| `REPSY_BACKUP_KEEP` | How many backups are kept | `7` |
| `REPSY_BACKUP_KEY_CHECK_INTERVAL` | How often Repsy checks that the newest backup is under the current master key, and backs up at once when there is none yet or the key was rotated | `PT15M` |
| `REPSY_BACKUP_DIRECTORY` | The directory store | `${STORAGE_BASE_PATH}/backups` |
| `REPSY_BACKUP_S3_BUCKET`, `REPSY_BACKUP_S3_PREFIX`, `REPSY_BACKUP_S3_ENDPOINT`, `REPSY_BACKUP_S3_REGION`, `REPSY_BACKUP_S3_ACCESS_KEY`, `REPSY_BACKUP_S3_SECRET_KEY`, `REPSY_BACKUP_S3_PATH_STYLE` | An S3 compatible store; without access keys the default AWS credentials chain is used | prefix `backups/`, region `us-east-1` |
| `REPSY_BACKUP_PG_DUMP`, `REPSY_BACKUP_PG_RESTORE`, `REPSY_BACKUP_PG_TIMEOUT` | The PostgreSQL client tools and how long one may run | `pg_dump`, `pg_restore`, `PT2H` |
| `REPSY_BACKUP_RESTORE` | Restores a backup at this start (see below): `latest` or a backup name | empty |

#### Restoring on a new machine

You need an empty installation (a new data volume, and an empty PostgreSQL database if you use one), the recovery file of the master key, and the same storage and backup settings as before: with `repsy-cloud`, the same `REPSY_CLOUD_URL` and link token `REPSY_CLOUD_STORAGE_TOKEN`.

1. Give Repsy the master key: copy the recovery file to `STORAGE_ENCRYPT_KEY_FILE` (mode 0600, in a directory only the Repsy user can read), or set `STORAGE_ENCRYPT_KEY` to its `master-key` value.
2. Start the image once with the `restore` command (or set `REPSY_BACKUP_RESTORE=latest`):

   ```bash
   docker run -d --name repsy \
     -v repsy-data:/app/data \
     -v /secure/repsy-storage-recovery.txt:/app/data/storage/keys/storage-master-key.txt:ro \
     -e STORAGE_BACKEND=repsy-cloud \
     -e REPSY_CLOUD_URL=https://repsy.io \
     -e REPSY_CLOUD_STORAGE_TOKEN="$LINK_TOKEN" \
     repo.repsy.io/repsy/os/repsy-s3:<release> restore
   ```

   Before the migrations, Repsy picks the newest backup of its database type that the master key opens, decrypts it and loads it into the empty database; then the migrations newer than the backup run and Repsy starts on the restored data, reading the artifacts from the storage. `restore <name>` restores a given backup instead. The start fails, and changes nothing, when the database is not empty, the key is missing, or no backup opens with it.
3. Remove the `restore` command (or `REPSY_BACKUP_RESTORE`) for the next starts: with it, a start on the now filled database fails on purpose.

### Migrating to encrypted storage

An installation that stores its objects as they are (the file system, or a plain S3 plugin) moves to encrypted Repsy Cloud storage in three steps (RPS-2970):

1. **Prepare.** Put the Repsy Cloud storage plugin in `/app/ext`, give it its settings, set `STORAGE_MIGRATION_TARGET=repsy-cloud` and restart. Keep `STORAGE_BACKEND` as it is: Repsy still serves every read and write from the current storage. Set up the master key on the key page (Security, Storage encryption), or give it in `STORAGE_ENCRYPT_KEY`. Start from an empty target.
2. **Copy.** An ADMIN starts the migration on the same page (or `POST /api/storage-migration/actions/start`). It copies every object, the trash included, through the encryption to the target, in the background, and reads each copy back to compare its SHA-256 with the original. Its progress is kept per repository in the database: a stop (the Stop button, or a restart) is taken up where it was. The page shows the objects and bytes copied, unchanged, deleted, skipped and failed. An object that fails its check is removed from the target and the run ends `FAILED`; the next run copies what is still missing. Every run after the first one that completed is a sync: it copies only what is new or changed and deletes from the target what is gone from the source.
3. **Switch.** Stop Repsy, run a last sync with the server stopped, then set `STORAGE_BACKEND=repsy-cloud`, remove `STORAGE_MIGRATION_TARGET` and start it. The last sync is the `migrate-storage` command of the image, which runs one migration and exits with 0 when it completed:

   ```bash
   docker run --rm --env-file repsy.env -v repsy-data:/app/data repo.repsy.io/repsy/os/repsy:latest migrate-storage
   ```

   The original storage is left as it was: keep it until the switched installation has proven itself.


### Content Security Policy

Repsy sends a `Content-Security-Policy` header with the panel SPA (`GET /`, every deep SPA route)
and its static assets (JS/CSS bundles, `index.html`). It is not sent with JSON API responses
(`/api/**`), which have nothing to enforce a policy against. This is a second barrier against a
sanitiser bypass in the README viewer or any future use of raw HTML injection in the panel: even if
one slips through, the browser itself refuses to load or run content the policy does not allow.

The built-in policy:

```
default-src 'self';
script-src 'self';
style-src 'self' 'unsafe-inline';
font-src 'self' data:;
img-src 'self' data:;
connect-src 'self' <app.allowed-origins>;
object-src 'none';
base-uri 'self';
frame-ancestors 'none';
form-action 'self' http://127.0.0.1:*;
```

The panel names no third-party host: it loads no analytics, tag manager, CDN stylesheet, web font
or avatar image from another origin, so it works with no outbound internet access.
`connect-src` additionally allows whatever origins `APP_ALLOWED_ORIGINS` allows (see
[Cross-Origin Requests (CORS)](#cross-origin-requests-cors)), since a browser calling the API
cross-origin from one of those origins is exactly what CORS was configured to allow.
`form-action` additionally allows `http://127.0.0.1:*`: the `/cli/auth` page posts a new access token to
the Repsy CLI listening on the user's own machine. If you replace the policy with `APP_CSP_POLICY`, keep that
source in `form-action`, or that sign-in cannot hand the token to the CLI (the page then offers the
copy-and-paste path). A CSP cannot name the IPv6 loopback `[::1]`, so a CLI that listens there is not reached.

- Set `APP_CSP_REPORT_ONLY=true` to send `Content-Security-Policy-Report-Only` instead while
  rolling a change out: violations are reported, nothing is blocked.
- Set `APP_CSP_POLICY` to replace the built-in policy outright, for example to allow a CDN or font
  host, without a rebuild.
- Set `APP_CSP_ENABLED=false` to turn the header off entirely (for example if a reverse proxy in
  front of Repsy already sends its own).

### Cross-Origin Requests (CORS)

By default the panel API is **same-origin only**: it sends no CORS headers, so a browser refuses to let a
page on another origin read its responses. That is what the Docker image needs, since it serves the
panel and the API from one origin (`API_BASE_URL` is empty).

Set `APP_ALLOWED_ORIGINS` to a comma-separated list of exact origins (for example
`https://panel.example.com`) when the panel is served from a different origin than the API: a
separately hosted single-page app, or the Docker image started with `API_BASE_URL` pointing at
another host. Exactly those origins are then allowed, with credentials; a request or preflight from
any other origin is rejected with `403`. Before this default changed, an unset variable reflected any
origin with credentials.

For local development, `mvn spring-boot:run` activates the `dev` profile
(`application-dev.yml`), which sets `APP_ALLOWED_ORIGINS` to `http://localhost:4200`, the Angular dev
server (`pnpm start`), unless you export the variable yourself. A packaged jar or image never
activates it.

This applies to the panel API port only. The repository port (`9090`, the one `mvn`, `npm`, `docker`
and the other package-manager clients talk to) sends no CORS headers at all: no browser calls it
cross-origin and the clients never send an `Origin`, so nothing is answered there whatever
`APP_ALLOWED_ORIGINS` says.

### Security headers

Besides the [Content Security Policy](#content-security-policy), Repsy sends these browser-facing
headers:

| Header | Where |
| --- | --- |
| `X-Content-Type-Options: nosniff` | Every response, on both ports (the repository port serves user-uploaded files) |
| `Referrer-Policy: strict-origin-when-cross-origin` | Every response on the panel API port |
| `X-Frame-Options: DENY` | Every response on the panel API port (the legacy twin of the CSP's `frame-ancestors 'none'`) |
| `Strict-Transport-Security: max-age=<APP_HSTS_MAX_AGE>` | Only when `APP_HSTS_MAX_AGE` is set to a positive number of seconds, and only on a secure request |

HSTS is opt-in because it is scoped to a host, not to a port: a browser that has seen it for a host
upgrades `http://host:8080` to HTTPS too, which would break the documented setup that serves the
panel on plain `:8080` and on TLS `:8443` of one host. Set it when everything on the host is HTTPS
only; a reverse proxy in front of Repsy normally owns it, and then it needs no setting here.

### Reverse Proxy

Repsy can run behind a reverse proxy (nginx, Traefik, Caddy, etc.) on a different public URL. The backend enables Spring Boot's `forward-headers-strategy: native`, which reads the `X-Forwarded-Proto`, `X-Forwarded-Host`, and `X-Forwarded-Port` headers to resolve the correct scheme/host/port instead of the internal `localhost:8080`/`:9090`.

For this to work, your proxy **must** forward these headers. Example nginx config:

```nginx
proxy_set_header Host $host;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_set_header X-Forwarded-Host $host;
proxy_set_header X-Forwarded-Port $server_port;
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
```

**Client address and the failed-login limit.** The [failed-login limit](#authenticating-from-ci) counts per client address, and behind a proxy that address is the one your proxy puts in `X-Forwarded-For`. Tomcat honours that header only when the connection comes from a trusted proxy: by default every private and loopback address (`server.tomcat.remoteip.internal-proxies`, for example `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` as an environment variable). A client that connects directly from a public address cannot choose its own address with the header. Two things have to hold behind your proxy:

- The proxy must **append** the connecting client to `X-Forwarded-For` (`$proxy_add_x_forwarded_for` in nginx), not forward the header as it received it, or a client could pick its own address and never be limited.
- The proxy must be a trusted proxy. Otherwise every request appears to come from the proxy's own address, all clients share one count, and one client sending wrong passwords could get everybody refused for the rest of the window.

If that happens, Repsy fails safe: the limit is generous (20 failures in 60 seconds), remembered passwords and deploy tokens keep working, and each blocked address is logged once per window at `INFO` level (`Client <address> made N failed password checks ...`), so an address that turns out to be your proxy tells you what to fix. `AUTH_THROTTLE_ENABLED=false` turns the limit off if you already rate-limit failed logins in the proxy.

> **Note:** The web UI's "how to connect" config snippets for repository operations (Maven, npm, pip, etc.) use the `REPO_BASE_URL` environment variable, resolved at container startup — set it to your public repository-operations URL (e.g. `https://repo.example.com`) when running behind a reverse proxy.

**npm tarball URLs.** The npm registry names itself in the `dist.tarball` of every version it serves, whatever host, port or scheme the publisher used (the npm CLI and Yarn 1 write `http://` even for an HTTPS registry). It takes the address from `REPO_BASE_URL` (the `repsy.npm.public-url` property) when that is set, and otherwise from each request (`Host` and the `X-Forwarded-*` headers above). Set `REPO_BASE_URL` when your proxy strips a path prefix or cannot send those headers, and when the proxy is not a trusted one, because the address cannot be derived from the request there. Nothing has to be migrated: versions published earlier are served with the new address too.

**NuGet resource URLs.** The NuGet service index (`/v3/index.json`), the registration (including the `packageContent` URL of each `.nupkg`) and the search results name their URLs with an address, and `dotnet restore` follows them. Like npm, NuGet takes that address from `REPO_BASE_URL` (the `repsy.nuget.public-url` property) when that is set, followed by the repository name (`https://repo.example.com/my-repo/v3/index.json`), and otherwise from each request (`Host` and the `X-Forwarded-*` headers above). Set `REPO_BASE_URL` when your proxy strips a path prefix or cannot send those headers, so that clients are not sent to your internal address.

## Usage

### First Login

1. Navigate to http://localhost:8080
2. Login with:
    - **Username**: `admin`
    - **Password**: the value you set for `ADMIN_INITIAL_PASSWORD`

### Username Casing

Usernames are case-sensitive. Users must use the exact casing chosen when the account was
created when signing in or changing a username; for example, `MixedCase123`, `mixedcase123`, and
`MIXEDCASE123` are distinct usernames. Username uniqueness is also checked with exact casing, so
different casing variants may be registered separately.

The admin user search is case-insensitive for convenience, so a search result may not be usable
for login unless its displayed casing is entered exactly.

### Repository Access

Repsy has no per-repository owners or access lists. What a caller may do depends only on whether
they are signed in, and on their role:

| Caller | Public repository | Private repository |
| --- | --- | --- |
| Anonymous | Read | No access |
| Signed-in `USER` | Read and write | Read and write |
| `ADMIN` | Everything a `USER` can do, plus manage | Everything a `USER` can do, plus manage |

"Private" therefore means **login required**, not "restricted to specific users". Every user account
on the instance can read and modify every repository, including private ones, and can see their
names. Only *manage* operations need the `ADMIN` role: creating a repository, renaming it or
changing its description and settings, deleting it, deleting its artifacts and versions, managing
its deploy tokens, and managing users.

The web UI and the package clients follow the same rule (RPS-1424). What removes stored files is a
manage operation on the wire too: `npm unpublish` (one version or the whole package) and deleting a
Helm chart version with `DELETE /api/charts/<name>/<version>` need the `ADMIN` role, and so does
deleting a Docker manifest or tag. A `USER` account and a deploy token are refused with `401` and a
challenge, as for any credential a package client is not allowed to use. Operations that only change what a repository
advertises, and keep every file, need write access: `npm deprecate`, `npm dist-tag add` and `rm`,
`cargo yank`, NuGet unlist and relist, and `gem yank`.

Deploy tokens are scoped to a single repository, so use one to give a CI job or an external party
access to that repository without a user account. A deploy token reads and, unless it is read-only,
writes; it **never** manages, so a CI credential can publish but cannot delete what it published. Only create user accounts for people you trust
with every repository on the instance; to keep repositories apart between teams, run one Repsy
instance per team.

### Version policy (RPS-2785)

A repository can restrict the version names a **new** upload may use (repository settings,
"Version Policy"; API: `versionPolicy`, `versionPattern` and, for Docker, `versionPolicyExemptTags`
in `PUT /api/repos/{repoName}/settings`). Off (`NONE`) by default.

- `SEMVER`: a [semver.org 2.0.0](https://semver.org) version. `1.0` and `v1.2.3` are refused; use
  `REGEX` for such versions.
- `CALVER`: a [calver.org](https://calver.org) format such as `YYYY.0M.MICRO` (tokens `YYYY`, `YY`,
  `0Y`, `MM`, `0M`, `WW`, `0W`, `DD`, `0D`, `MAJOR`, `MINOR`, `MICRO`, `MODIFIER`; separators
  `. - _ +`). Month, week and day are checked to be in range.
- `REGEX`: a regular expression (RE2 syntax) that must match the whole version. It runs on RE2/J,
  which matches in linear time, so no pattern can make an upload hang.

An upload the policy refuses is answered `403` with `versionPolicyViolated`. Only a new version is
checked: another file of an existing version, a redeploy, a new SNAPSHOT build of a registered
version, a deprecate, yank or tag change, every download and proxied content are not. Go versions
are judged without their `v` (`v1.2.3` as `1.2.3`). For Docker the version is the tag: a push by
digest and the tags on the repository's exempt list (`latest`, `stable`, ...) are never checked.

### Docker Registry Semantics

- **Manifests are content-addressed.** A manifest is stored once per image and digest and stays
  pullable by that digest, `docker pull repo/image@sha256:...`, whatever happens to the tags that
  point at it. The registry stores the `sha256` and the `sha512` digest of every manifest, so it is
  addressable by either, and it answers in the algorithm the client used: a reference by `sha512`
  gets a `sha512` `Docker-Content-Digest` back (on push, `GET` and `HEAD`, and in the push's
  `Location`), a tag or a `sha256` reference the `sha256` one. A manifest pushed by a digest never
  becomes a tag, and a `sha512` reference that is not the manifest's own digest is refused with
  `400 DIGEST_INVALID`. A manifest written by an earlier version is addressable by its `sha512`
  once the repair job below has recorded it (or the same bytes are pushed again).
- **A tag is a movable pointer.** Pushing a tag again with a different manifest (when the
  repository allows overriding) moves the pointer; the manifest it pointed at before stays stored
  and pullable by its digest. Pushing the manifest a tag already points at changes nothing.
  Deleting a tag in the web UI removes the pointer only, in the same way.
- **"Pull by Digest Only"** (repository settings, Docker repositories; API: `digestOnlyPull` in
  `PUT /api/repos/{repoName}/settings`, off by default, RPS-2784) protects clients against a tag
  that is moved, for example a supply chain attack that pushes a new image under a known tag. When
  it is on, a `GET` or `HEAD` of a manifest by tag is refused with `403 DENIED`
  (`dockerPullByTagDisabled`), and an image is pulled only as `docker pull repo/image@sha256:...`.
  Pulls by digest, blobs, the tag list and pushes (by tag too) are unaffected, so the tag list and
  the web UI still show which digest to pin; on such a repository the web UI offers
  `docker pull ...@sha256:...` instead of a tag. Use it together with denying overrides.
- **An image lives as long as it stores a manifest.** Deleting the last tag of an image does not
  delete the image: its manifests stay pullable by digest, so the web UI keeps listing it as "No
  tags", with how many untagged manifests it still stores and their size, and its page offers
  "Delete untagged manifests" and "Delete image". The image is removed automatically when its last
  manifest goes, whether by a protocol `DELETE` by digest or by "Delete untagged manifests"; the next
  push of that name creates it again.
- **Untagged manifests accumulate.** Nothing deletes a manifest automatically, so every override
  and every deleted tag leaves the previous manifest, and the layers only it used, on disk and in
  the repository's usage until you remove them with **"Delete untagged manifests"** in the
  repository settings, or one at a time with a protocol `DELETE` by digest (below). Deleting a whole
  image removes its manifests too (a manifest file that
  another image of the repository shares is kept until the last image that has it is gone).
- **"Delete untagged manifests"** (repository settings, needs the manage permission; API:
  `DELETE /api/docker/images/manifests/{repoName}/untagged`, optionally `?image=<name>`) deletes
  every manifest that no tag points to, directly or through a tag's index, together with its file,
  and refunds the disk usage right away. Those manifests stop being pullable by digest. It then
  deletes the layers that no manifest uses any more, which is what actually frees the space: the
  manifest files themselves are only kilobytes. The layer blobs are deleted in the background, and
  the usage drops as they go. Run it when nobody is pushing to the repository: a manifest pushed by
  digest whose tag or index has not arrived yet counts as untagged, and a client pushing an index
  right after would have to push that manifest again.
- **"Delete orphan layers"** in the repository settings deletes the layer blobs that no manifest
  uses (for example, left by a refused push). It does not touch manifests, so it frees nothing that
  an untagged manifest still uses: use "Delete untagged manifests" first, which runs this sweep
  itself, and "Delete orphan layers" for blobs no manifest ever used.
- **`DELETE /v2/<name>/manifests/<reference>` needs the MANAGE permission** (an admin user, the
  same as the operations of the repository settings page). A client that deletes manifests, such as
  `crane delete`, works with the credentials it was logged in with; a deploy token, which only reads
  and writes, is refused with `401`, and so is a user without the admin role.
  - By **digest** (`sha256:` or `sha512:`) it deletes the manifest and every tag that points at it,
    so neither the digest nor those tags can be pulled afterwards, as the distribution specification
    describes. It answers `202 Accepted`; a digest the image does not have is `404 MANIFEST_UNKNOWN`
    (a malformed one is `400 DIGEST_INVALID`). The manifests an index lists are not deleted with
    it: another index may still list them, so they stay, untagged, until they are deleted by their
    own digest or by "Delete untagged manifests". The manifest file is deleted (and its bytes
    released from the repository's usage) unless another image of the repository has the same
    manifest.
  - By **tag** it deletes that tag only, like deleting a tag in the web UI: the manifest stays
    pullable by its digest. It answers `202 Accepted`; an unknown tag is `404 MANIFEST_UNKNOWN`.
  - The layers a deleted manifest used are not deleted with it: "Delete orphan layers" (or "Delete
    untagged manifests", which runs that sweep) removes the ones no manifest uses any more.
- There is no `tags/list` or referrers API yet.

### Go Module Semantics

- **A module lasts as long as it has a version.** Deleting the last version of a Go module in the
  web UI (or with `DELETE /api/go/modules/{repoName}/versions`) also deletes the module: it leaves
  the module list and its stored files are moved to the trash, like the version's own. Publishing a
  version of that path again creates the module again. Deleting a module as a whole is the same
  operation for all of its versions. The disk usage of what was deleted is given back to the
  repository, and a deleted version is reported to the vulnerability scanner as deleted.
- **The Go proxy answers as it does for a module that was never published.** `@v/list` and `@latest`
  of a module without versions are `404` with a `text/plain` body, so the `go` command tries the
  next `GOPROXY` entry instead of taking an empty list as an answer.
- A delete and a publish of the same module take turns, so a publish that arrives while the last
  version is being deleted is stored, in a module that is created again, and never fails.

### Signed Maven Deploys

A Maven repository's key store (panel API, `/api/mvn/key-stores/{repoName}/public-keys`) can hold
armored OpenPGP public keys directly, in addition to the key-server hosts it already supports. When
a `.pom.asc` signature is verified, its registered public keys are consulted first, before any key
server. This lets a signature made with a key that is never published to a public server — a
company-internal key, a CI key, a freshly generated key — verify without network access. A
signature whose key is neither registered nor found on any allowed or default key server is
refused with `404` and nothing is stored. A key block a key server answered is remembered for ten
minutes, so a deploy with many signatures by one key asks the server once.

Two per-repository settings (repository settings page, or `PUT /api/repos/{repoName}/settings`
with `pgpVerifyAllSignaturesEnabled` / `pgpKeyServerLookupEnabled`; Maven repositories only) change
what is verified and where keys are looked up:

- **Default (`pgpVerifyAllSignaturesEnabled` off):** only the `.pom.asc` is verified. Any other
  signature (`.jar.asc`, `-sources.jar.asc`, `.module.asc`, ...) is stored as it is sent, and a
  version shows *Signed* when its POM signature verified.
- **Verify every signature (`pgpVerifyAllSignaturesEnabled` on):** every artifact `.asc` is verified
  against the file it signs before it is stored, exactly like the `.pom.asc`: a signature that does
  not match answers `422` and stores nothing. A version then shows *Signed* only when every file of
  it that a signing tool signs (the POM, the jar, every classifier jar, the `.module`, ... but not
  checksums, signatures or `maven-metadata.xml`) has a verified signature, so a partly signed
  release stays *Unsigned*. Files and signatures may arrive in **any order**, which a real
  `mvn deploy` needs: Maven uploads the files of a deploy in parallel, so the signature of a large
  file can reach Repsy before the file, or before the POM that registers the version. Such a
  signature is answered `200` and held: it is not stored, not served (`GET` answers `404`) and not
  charged, and it is verified when the file it signs arrives (or when the POM registers the
  version), then stored and recorded. If it does not verify, the file's upload fails with
  `422 pendingSignatureNotVerified` (a new file is taken back out of the repository, and the held
  signature is dropped so an upload of both again starts clean); if the signer's key cannot be found
  then, it fails with `404` and the signature stays held. A held signature that no file claims is
  deleted after `PENDING_SIGNATURE_TTL` (`PT24H`, see the configuration table); a re-sent signature
  replaces the one that is held. A signature that is not an OpenPGP signature at all is still
  refused at once with `422 artifactSignatureNotVerified`. A repository that does not verify every
  signature holds nothing: there a `.pom.asc` before its POM is refused with `404` as before.
  Uploading a new file, or storing a file again (with *Allow override*), makes the version
  *Unsigned* until that file's signature is uploaded and verified. For a snapshot only the files of
  its newest build count. Turning the setting on or off recomputes *Signed* of every existing
  version of the repository in the background, under the rule of the new setting (with it off, a
  version is *Signed* when its POM signature is verified; with it on, when every file has a
  verified signature). The settings request does not wait for it, so a large repository shows the
  new values within moments, not at once. A signature that was stored while the setting was off was
  never verified, so turning the setting on verifies it then, in that same background run, file by
  file and with the same key rules as an upload (registered keys first, key servers if the lookup
  is on): an honest publisher's versions stay *Signed*. A stored signature that does not verify, or
  whose key cannot be found, does not count and its version shows *Unsigned* until the file and
  signature are uploaded again (or the key is registered and the setting turned off and on again). Turning it off
  leaves held signatures alone: they are deleted when they expire.
- **Air-gapped registries (`pgpKeyServerLookupEnabled` off):** the repository consults its
  registered keys only. A signature made with a key that is not registered is refused at once with
  `404 artifactSigningKeyNotRegistered`, without contacting any key server (custom hosts,
  `keyserver.ubuntu.com` or `keys.openpgp.org`), so no network call and no timeout wait. Defaults to
  on.

### Maven *Allow override* and SNAPSHOTs

With *Allow override* off, a Maven repository refuses to store a file that already exists
(`403 artifactOverrideIsProhibited`), with one exception: a SNAPSHOT can always be deployed again.

- **Releases are immutable.** Any file of a release version that already exists is refused.
- **A timestamped SNAPSHOT build is immutable.** `mvn deploy` and Gradle write a new build
  (`lib-1.0-20260921.101010-2.jar`) on every deploy, so a redeploy never touches an existing file,
  and a file of an existing build is refused like a release file.
- **A non-unique SNAPSHOT is replaced.** sbt and Apache Ivy deploy `lib-1.0-SNAPSHOT.pom/.jar` (and
  their checksums, and classifier jars) under those literal names every time, so a repeated deploy
  replaces the files instead of adding a build. That is accepted, as it is on Nexus and Artifactory,
  and it is what makes the setting behave the same for every client.
- The *Snapshots* switch of the repository still decides: with it off, a SNAPSHOT is refused in
  both forms.

The panel shows the version of a SNAPSHOT that carries no `maven-metadata.xml` (what sbt and Ivy
leave) with the newest POM stored for it: the POM of the newest timestamped build, or the literal
`-SNAPSHOT` POM when there is no build. The same goes for a `maven-metadata.xml` that cannot be
parsed, and a manual vulnerability scan of such a SNAPSHOT scans its newest stored jar.

### Apache Ivy Clients

The web UI's Maven configuration dialog shows this setup with your repository URL and username filled
in. Apache Ivy reads a Maven repository through an `ibiblio` resolver in Maven-compatible mode; put
this in `ivysettings.xml` (`repo.example.com` is your `REPO_BASE_URL` host, `my-repo` the repository):

```xml
<ivysettings>
  <settings defaultResolver="repsy"/>
  <credentials host="repo.example.com"
               realm="Repsy"
               username="YOUR_USERNAME"
               passwd="YOUR_PASSWORD"/>
  <resolvers>
    <ibiblio name="repsy" m2compatible="true" root="https://repo.example.com/my-repo/"/>
  </resolvers>
</ivysettings>
```

- **Credentials:** Ivy looks them up by host (without the port) and realm. Repsy challenges with
  `Basic realm="Repsy"`, so set `realm="Repsy"`: a `<credentials>` without a realm (or with another
  one) sends no credentials and every request is answered `401`. Earlier versions used a longer
  realm name: if your `ivysettings.xml` still names that, change it to `Repsy` (the same goes for the
  realm in sbt's `Credentials(realm, host, user, password)`). With a
  [deploy token](#repository-access), use it as `passwd`; the `username` can be empty.
- **Publishing needs a POM.** A version is registered (and shows up in the web UI) by its POM, so list
  a `pom` artifact next to the jar in the `<publications>` of your `ivy.xml` and create it with
  `ivy:makepom`:

  ```xml
  <ivy-module version="2.0">
    <info organisation="com.example" module="my-lib" revision="1.0.0"/>
    <configurations>
      <conf name="default"/>
    </configurations>
    <publications>
      <artifact name="my-lib" type="jar" ext="jar" conf="default"/>
      <artifact name="my-lib" type="pom" ext="pom" conf="default"/>
    </publications>
  </ivy-module>
  ```

  ```xml
  <project name="my-lib" xmlns:ivy="antlib:org.apache.ivy.ant">
    <target name="publish">
      <ivy:settings file="ivysettings.xml"/>
      <ivy:resolve file="ivy.xml"/>
      <ivy:makepom ivyfile="ivy.xml" pomfile="build/my-lib.pom"/>
      <ivy:publish resolver="repsy" pubrevision="1.0.0" publishivy="false">
        <artifacts pattern="build/[artifact].[ext]"/>
      </ivy:publish>
    </target>
  </project>
  ```

- **`publishivy="false"`** on `ivy:publish` (it is an attribute of the task, not of the resolver).
  Otherwise Ivy also uploads its own ivy file, as `ivy-<revision>.xml` after the jar and the POM, which
  Repsy refuses with `400 invalidArtifactPath`: the build fails, although the jar and the POM are
  already stored.
- **Dependencies:** if the module has `<dependencies>`, give `ivy:makepom` a
  `<mapping conf="default" scope="compile"/>` (a child element of the task). Without a mapping every
  dependency is written to the POM as `<optional>true</optional>`, and a consumer does not resolve it
  transitively.
- **Republishing:** Ivy's `overwrite` defaults to `false`, so Ivy itself refuses to publish over a file
  that already exists ("destination file exists and overwrite == false"). Set `overwrite="true"` on
  `ivy:publish` to republish a SNAPSHOT; for a release, Repsy's *Allow override* setting still decides.
- **Reading:** the same `ivysettings.xml` resolves dependencies. A dependency on an artifact published
  like this can use the `default` configuration (`conf="default->default"`), as the dependency line on a
  version's page in the panel does, which asks for the jar only; a dependency without a `conf` resolves
  as well, because Repsy answers `404` for the `sources` and `javadoc` artifacts the artifact does not
  have and Ivy then skips them.
- **`maven-metadata.xml`:** Ivy, sbt and a raw `PUT` publish none, so there is no file to store. Repsy
  answers a `GET` or `HEAD` of the artifact-level `<group path>/<artifact>/maven-metadata.xml` (and of
  its `.md5`, `.sha1`, `.sha256` and `.sha512`) from the versions it has registered when no client
  stored one, so Maven `LATEST`, `RELEASE` and version ranges, Gradle `1.+` and sbt `latest.release`
  resolve for such artifacts. A file a client did store is served as it is, and it is kept complete:
  when a POM registers a version that the stored file lacks (an artifact that `mvn deploy` or Gradle
  published first and that Ivy or sbt then adds a version to), Repsy adds the version to the file,
  sorts the versions, recomputes `latest`, `release` and `lastUpdated` (`latest` is the highest
  version, not the last one deployed), rewrites the checksums that are stored next to it and deletes
  a stored `maven-metadata.xml.asc`, which no longer verifies. It only ever adds: a version the file
  lists that Repsy does not know is kept, and a file that cannot be parsed is left untouched. A
  later `mvn deploy` of the artifact finds the file and stores it with its own version added. Two
  clients publishing the same artifact at the same moment can still lose a version, when a client
  uploads a file it computed from a copy read before the other's version was added; the next POM
  registered for the artifact lists it again.
  Maven's plugin prefix lookup (`mvn hello:hi`, with the plugin's group in `pluginGroups`) reads the
  group-level `<group path>/maven-metadata.xml` instead, which `mvn deploy` uploads for a plugin but
  Gradle's `maven-publish`, sbt, Ivy and a raw `PUT` do not. Repsy answers a `GET` or `HEAD` of that file
  (and of its four checksums) too, from the plugins it has registered for the group, when none is stored:
  a `<plugins>` list with each plugin's name, prefix and artifactId, ordered by artifactId. The prefix
  is the plugin's own `goalPrefix`, which its jar names in `META-INF/maven/plugin.xml`, when the jar is
  stored before the POM (the order of Gradle's `maven-publish`; `mvn deploy` stores the file with the
  real prefix itself), and otherwise the one `maven-plugin-plugin` derives from the artifactId
  (`hello-maven-plugin` and `maven-hello-plugin` give `hello`, `maven-plugin-plugin` gives `plugin`).
  It is read once, when the POM registers, so a client that sends the POM before the jar gets the
  derived prefix until it uploads the POM again; the prefix of the artifact is that of its latest POM.
  A jar that cannot be read, has no descriptor, describes another artifact or names something that is
  not a usable prefix falls back to the derived one and never fails the upload. A stored group-level file is served as it is, and it is kept complete like the
  artifact-level one: when the POM of a plugin registers and the stored file does not list its
  artifactId (a plugin that `mvn deploy` published first and that Gradle, sbt or Ivy then adds a second
  plugin to), Repsy appends a `<plugin>` entry (name, prefix, artifactId) for it, and for any other
  plugin it has registered for the group that the file lacks, after the entries that are there, rewrites
  the checksums that are stored next to it and deletes a stored `maven-metadata.xml.asc`. It never
  changes or removes an entry, and leaves untouched a file it cannot parse and a file that lists
  versions and no plugins (the artifact-level file of the same path, see below). A plugin that sets its
  own `goalPrefix` and is published by `mvn deploy` into a group whose file is stored already can end up
  listed twice, under the prefix derived from its artifactId (added when its POM arrived, before its
  jar, in Maven's order) and under its own (merged in by Maven afterwards); Maven finds the plugin by either. The path of that file has the
  shape of an artifact-level one (`com/acme/tools/maven-metadata.xml` is both the artifact `tools` of
  `com.acme` and the group `com.acme.tools`), so the artifact-level answer comes first and the
  group-level one is given only when no artifact of that name is registered.
  Nothing generated is stored: it is not in the directory listing and is never signed (`.asc` is a
  `404`). The version-level `<version>-SNAPSHOT/maven-metadata.xml` is not generated (RPS-1438): Maven
  and Gradle publish it themselves for a unique SNAPSHOT, and Ivy and sbt publish a non-unique one under
  its literal `-SNAPSHOT` file names, which Maven, Gradle and Ivy resolve without it, so no client
  needs Repsy to write it.

### Authenticating from CI

Prefer a [deploy token](#repository-access) for CI jobs, build servers and anything else that
sends credentials on every request (a Maven build that resolves hundreds of dependencies, a
`docker pull` of an image with many layers). A deploy token is checked with a single fast hash. A
user password is stored with BCrypt, which is slow on purpose, so an HTTP Basic request with a
username and password costs one BCrypt verification (tens of milliseconds of CPU) unless Repsy has
already seen that password succeed.

Repsy remembers successful Basic password checks for `BASIC_AUTH_CACHE_TTL_SECONDS` (5 minutes by
default), which removes that cost for clients that send the same credentials repeatedly. In a
local measurement of 300 authenticated API requests, this took a request from about 47 ms to under
2 ms, and the throughput of 8 concurrent clients from about 120 to about 1,700 requests per second.
The cache holds only a keyed digest, never a password. A changed password, a deleted user or a
changed role takes effect on the next request, and a wrong password or an unknown username is
never remembered, so it is checked and answered exactly as before. Set `BASIC_AUTH_CACHE_ENABLED`
to `false` to turn the cache off.

The cache does not make a *failed* login cheaper, so Repsy limits those instead. Every client, told
apart by its address (see [Reverse Proxy](#reverse-proxy)), may make `AUTH_THROTTLE_MAX_FAILURES`
failed password checks (20 by default) per `AUTH_THROTTLE_WINDOW_SECONDS` (60 seconds by default).
The repository ports, the `/api` routes that take Basic credentials and the web UI login all count
into the same number. After that the client's next password check is answered with
`429 Too Many Requests` and a `Retry-After` header (the seconds left in the window) without spending
a BCrypt verification, until the window ends. That caps what a flood of wrong credentials costs at
about a second of CPU per client and minute. A client that keeps going, and uses up its failures in
`AUTH_THROTTLE_BAN_AFTER_BLOCKED_WINDOWS` windows in a row (3 by default), is then refused outright
for `AUTH_THROTTLE_BAN_SECONDS` (one hour by default), with the rest of the ban in `Retry-After`;
its remembered passwords stop working for that time too. The ban is kept in memory, so a restart
clears it, and with several instances each bans for itself. Set `AUTH_THROTTLE_BAN_SECONDS` to `0`
to keep only the window, or `AUTH_THROTTLE_ENABLED` to `false` to turn the limit off.

- **What counts:** a failed password verification (a wrong password, or a username that does not
  exist) and a credential sent as a `Bearer` value that Repsy does not recognise: a deploy token
  that was revoked, rotated or belongs to another repository, or a forged token (npm's
  `_authToken`, a NuGet API key, a Cargo or Ruby token). A validly signed token that has merely
  expired is recognised and does not count (it is answered `sessionExpired`), so a long `docker
  push` whose token runs out does not spend the budget of everyone behind the same address.
  All of them count the same and are refused the same way (`401 unAuthorized`), so the limit never
  reveals which usernames exist, and it is keyed on the client, never on the username. A request
  that succeeds, a valid deploy token, a valid bearer token, a recognised token that is refused
  (revoked or read-only for a write, or without the admin role for a management call) and a
  request that carries no username do not count, and a success does not reset the count: only the
  end of the window does.
- **A stale token in CI:** a job that keeps sending a rotated or revoked token (an old
  `NPM_TOKEN`, an outdated `--api-key`) spends the same budget as a wrong password. `npm install`
  sends many requests at once, so one stale token can use up the 20 failures within a second and
  block the address for the rest of the window, until the token is fixed. Valid tokens keep
  working while an address is blocked. Rotate the secret in the job as soon as you revoke it in
  Repsy.
- **Shared addresses:** many users behind one address (a company NAT, shared CI egress) share one
  count. A password Repsy remembers (see above), a valid deploy token and a valid bearer token cost no verification and keep
  working for a client that is over the limit, so a CI job is not locked out by a neighbour that
  sends wrong passwords. A client that keeps sending guesses after it was blocked (ten times the
  limit) loses that as well until its window ends. Raise `AUTH_THROTTLE_MAX_FAILURES` if a shared
  address regularly trips the limit.
- **Package managers:** none of them is sent a `WWW-Authenticate` challenge with the 429, so none
  asks for credentials again in a loop. Maven and npm retry with a backoff; pip, twine, cargo, go,
  NuGet, gem and bundler show the HTTP error; Docker and Helm print `toomanyrequests`. Fix the
  credentials in the job and wait for the `Retry-After` time.
- **IPv6:** the client is the address's `/64` network, not the full address, since a single
  subscriber or site normally holds a whole `/64`. Two addresses of the same `/64` share one count.

A rate limit in your reverse proxy can be used in addition: it can also cap the request rate as a
whole, which this limit does not do.

For detailed information on creating repositories, managing deploy tokens, and using different protocols (Golang, Cargo(Rust), Maven, npm, PyPI, Docker), see the [documentation](https://docs.repsy.io).

## Troubleshooting

### Common Issues

**Port already in use:**
```bash
# Check what's using port 8080 or 9090
lsof -i :8080
lsof -i :9090
```

**Database connection failed:**
```bash
# Check if PostgreSQL is running
docker ps | grep postgres

# Check PostgreSQL logs
docker logs repsy-postgres
```

**Admin user not created:**
```bash
# Check application logs
docker logs repsy

# Verify ADMIN_INITIAL_PASSWORD was set
docker exec repsy env | grep ADMIN
```

**Can't login:**
- Verify `ADMIN_INITIAL_PASSWORD` was set before the first startup
- <a id="forgot-admin-password"></a>**Forgot admin password?** Create an empty file named after the user in the password reset
  directory, from inside the container. No database access is needed, and it works for any user, not
  only for an admin. In the Docker image the directory is `/app/data/password-reset`:
  ```bash
  # Docker
  docker exec repsy touch /app/data/password-reset/admin
  docker logs repsy 2>&1 | grep "New password"

  # Kubernetes
  kubectl exec deploy/repsy -- touch /app/data/password-reset/admin
  kubectl logs deploy/repsy | grep "New password"
  ```
  Within a few seconds (`PASSWORD_RESET_MARKER_POLL_INTERVAL`) Repsy removes the file, generates a
  new random password for that user, revokes every session and refresh token of the account, and
  logs one line at `WARN`:
  ```
  Password of user admin has been reset by the marker file /app/data/password-reset/admin. New password: <password>
  ```
  Copy the password from the log, sign in and change it under Profile: the log may be shipped
  elsewhere. The file is removed before the password is changed, so a marker is applied only once.
  The file name must be a valid username (lower-case letters, digits, `_` and `-`, 3 to 25
  characters), and its content is never read. A marker for a user that does not exist is removed
  with a warning. Symlinks and directories are ignored. Outside the image, or with a different
  `PASSWORD_RESET_MARKER_DIR`, use the directory you configured (`<STORAGE_BASE_PATH>/password-reset`
  by default).

  **While Repsy is stopped** (for example, with the embedded H2 database, whose file only one process
  can open), put the marker on the data volume and start Repsy: the directory is read once at
  startup. Create it with the Repsy image itself, not with a root shell such as `alpine`: the image
  runs as `appuser`, so the marker (and the directory, if the volume was created by an image that
  predates this feature and does not have it yet) belongs to the user Repsy runs as. A directory
  created by root cannot be emptied by Repsy: it logs the error `Could not apply the password reset marker`
  and leaves the file in place.
  ```bash
  docker stop repsy
  docker run --rm -v repsy-data:/app/data --entrypoint sh repo.repsy.io/repsy/os/repsy:latest \
    -c 'mkdir -p /app/data/password-reset && touch /app/data/password-reset/admin'
  docker start repsy
  docker logs repsy 2>&1 | grep "New password"
  ```
  If the log shows more than one `New password` line for the same user (a marker and an emptied
  hash, see below, applied at the same startup), use the last one.

  **If the marker does nothing:** check that `PASSWORD_RESET_MARKER_ENABLED` is not `false`, and that
  the directory is writable by the user Repsy runs as (`appuser` in the image; a bind-mounted
  `/app/data` owned by root makes Repsy log `Could not create the password reset marker directory`
  at startup; a marker Repsy cannot delete, for example on a read-only volume, is not applied and is
  logged at `ERROR` as `Could not apply the password reset marker`, once per file, not on every
  poll). Anyone who can write to that directory can lock an account out (the account then has a
  password only the log holds), which is why it is a directory of its own, outside the protocol
  storage tree in the Docker image. Set `PASSWORD_RESET_MARKER_ENABLED=false` if you do not want it.

  **Alternative, without the marker directory (older images):** reset the password by setting the
  hash to an empty string in the database (not `NULL`: a `NULL` hash is a user that single sign-on made, which has no password):
  ```sql
  -- Connect to PostgreSQL
  docker exec -it repsy-postgres psql -U repsy -d repsy

  -- Reset the password of every admin
  UPDATE users SET hash = '' WHERE role = 'ADMIN';

  -- Or of a single admin
  UPDATE users SET hash = '' WHERE role = 'ADMIN' AND username = 'admin';

  -- Exit and restart the application
  \q
  docker restart repsy

  -- Check logs for the new random password
  docker logs repsy | grep "Admin password"
  ```
  On the next startup the application generates a new random password for every admin whose hash
  is empty and logs it, one line per admin.

  **On the embedded H2 database** there is no `psql`, and the database file is locked while the
  application runs, so stop it first and run the H2 shell once against the database file of your
  `DB_URL` (`/app/data/repsy` for the default URL in the
  [environment variables](#environment-variables)) with the `DB_USERNAME` and `DB_PASSWORD` the
  application uses (`repsy` / `repsy123` by default):
  ```bash
  docker stop repsy

  docker run --rm -v repsy-data:/app/data --entrypoint java repo.repsy.io/repsy/os/repsy:latest \
    -Dloader.main=org.h2.tools.Shell -cp /app/app.jar \
    org.springframework.boot.loader.launch.PropertiesLauncher \
    -url "jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE" \
    -user repsy -password repsy123 \
    -sql "UPDATE users SET hash = '' WHERE role = 'ADMIN'"

  docker start repsy

  # Check logs for the new random password
  docker logs repsy | grep "Admin password"
  ```
  Keep `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE` in that URL even if your `DB_URL` differs: the tables
  have lower-case names, and without `DATABASE_TO_LOWER=TRUE` the statement fails with
  `Table "USERS" not found`. To reset a single admin, append `AND username = 'admin'` to the
  statement.

**Vulnerability scans failing with 401/500:**
- Check that `TRIVY_SCANNER_API_KEY` (repsy-backend) and `SCANNER_API_KEY` (`repsy-scanner-trivy`) are set to the exact same value — a mismatch causes the scanner to reject requests.

**Docker scans failing:**
- Remember that `DOCKER_INTERNAL_REGISTRY_BASE_URL` is resolved from the **scanner container's** point of view, not the backend's — it must never be `localhost`. Use `host.docker.internal` (hybrid topology, backend on host) or the backend's service name (e.g. `http://repsy:9090`, full-compose topology) instead.

### Logs

```bash
docker logs -f repsy
docker logs -f repsy-postgres
```

### Reset Everything

```bash
# Stop and remove container
docker rm -f repsy

# Remove the named volume: it holds the H2 database and the artifact files (/app/data/storage)
docker volume rm repsy-data

# Start fresh (H2 example)
docker run -d \
  --name repsy \
  -p 8080:8080 \
  -p 9090:9090 \
  -e ADMIN_INITIAL_PASSWORD=YourSecurePassword123 \
  -v repsy-data:/app/data \
  repo.repsy.io/repsy/os/repsy:latest
```

## Development

This section is for developers who want to contribute to or modify Repsy.

### Prerequisites

- **Java**: JDK 25
- **Spring Boot**: 4.0.5
- **PostgreSQL**: 18
- **Angular**: 21
- **Maven**: 3.9.7 or higher
- **Node.js** 24.x (>=24.0.0 <25.0.0)

### Project Structure

```
repsy/
├── repsy-backend/          # Spring Boot backend
│   ├── src/main/java/         # Java source code
│   ├── src/main/resources/    # Configuration files
│   └── src/test/              # Unit (*Test) and integration (*IT) tests
├── repsy-frontend/         # Angular frontend
│   ├── src/app/               # Angular components
│   └── src/assets/            # Static assets
├── libs/                      # Shared libraries
│   ├── protocol-router/       # Protocol routing
│   ├── multiport/             # Multi-port handling
│   └── storage/               # Storage layer
└── repsy-protocols/           # Protocol implementations
```

### Development Setup

```bash
# 1. Start PostgreSQL for development
docker run -d \
  --name repsy-postgres \
  -e POSTGRES_DB=repsy \
  -e POSTGRES_USER=repsy \
  -e POSTGRES_PASSWORD=repsy_123 \
  -p 5432:5432 \
  postgres:18

# 2. Build backend
mvn clean install -DskipTests

# 3. Run backend in development mode
cd repsy-backend
mvn spring-boot:run

# 4. In another terminal, run frontend
cd repsy-frontend
pnpm install
pnpm start
```

Access development environment:
- **Frontend (Web UI)**: http://localhost:4200 (with hot reload)
  (`mvn spring-boot:run` activates the `dev` profile, which lets the dev server at `:4200` call the API cross-origin; see [Cross-Origin Requests (CORS)](#cross-origin-requests-cors))
- **Backend API**: http://localhost:8080
- **Repository Operations**: http://localhost:9090
- To inspect the embedded H2 database directly, stop the app and open the database file with the H2 shell (see "Troubleshooting" below) — the TCP server (`H2_TCP_SERVER_ENABLED=true`) only binds inside the container/host loopback, so it is not reachable from an external client and is not a supported inspection path


### Building for Production

```bash
# Build Docker image (run from repo root)
docker build -f Dockerfile -t repsy:latest .
```

### Running Tests

```bash
# Unit tests only (*Test.java) - no Docker needed
mvn test

# Unit + integration tests (*IT.java) - requires a running Docker daemon
mvn verify
```

Unit tests are named `*Test` and run in Surefire; integration tests are named `*IT` and run in Failsafe. Integration tests use [Testcontainers](https://testcontainers.com/) to start a real PostgreSQL 18 container.

To run a single integration test class:

```bash
mvn verify -pl repsy-backend -am -Dit.test=ProfileControllerIT
```

### Code Style

- **Java**: Follow Google Java Style Guide
- **TypeScript/Angular**: Follow Angular Style Guide
- **Commits**: Use conventional commits format

### Database Migrations

Migrations are managed with Flyway in `src/main/resources/db/migration/`.

```bash
# File format: V{version}__{description}.sql
# Example: V0002__add_user_roles.sql
```

### Contributing

1. Fork the repository
2. Create feature branch: `git checkout -b feature/amazing-feature`
3. Commit changes: `git commit -m 'feat: add amazing feature'`
4. Push to branch: `git push origin feature/amazing-feature`
5. Open Pull Request

**Contribution Guidelines:**
- Write tests for new features
- Update documentation
- Follow existing code style
- Keep commits atomic and well-described

## License

This project is licensed under the Apache License, Version 2.0 - see the [LICENSE.txt](LICENSE.txt) file for details.

## Support

- **Documentation**: [docs.repsy.io](https://docs.repsy.io)
- **Issues**: [GitHub Issues](https://github.com/repsyio/repsy/issues)

---

Developed using Spring Boot and Angular
